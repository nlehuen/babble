# Soundness regressions: `ownership` (`O2`, `O3`, `O4`) unique capture, projection, fresh containers & exclusivity

Promoted from `BIP032` quarantine (`ownership_o3_closure_capture_unique_fbip.batest.md`, `ownership_o4_collection_get_mut_exclusivity.batest.md`, `ownership_o4_mut_exclusivity_field_alias.batest.md`, `ownership_o4_mut_exclusivity_closure_capture.batest.md`, `ownership_o4_mut_exclusivity_match_rest_slice.batest.md`, `ownership_o3_fresh_container_view_aliases_shared_arg.batest.md`, `ownership_o4_mut_exclusivity_container_and_recurse.batest.md`, `ownership_o4_mut_exclusivity_loop_match_closure_alias.batest.md`, `effects_e2_operator_method_launders_calling_and_borrow.batest.md`, `ownership_o3_branch_join_unique_alias.batest.md`, `ownership_o3_stored_local_returned_unique.batest.md`, `ownership_o1_for_loop_iterator_escapes.batest.md`, `ownership_o2_match_binding_pattern_unique.batest.md`, `ownership_o3_operator_method_unique_param.batest.md`, `ownership_o3_try_finally_stale_unique.batest.md`, `ownership_o2_collection_from_frozen_strips_frozen_elements.batest.md`) and sister vectors covering `InitEffectAnalyzer`, `MatchEffectAnalyzer`, `Reachability`, `EffectBodyWalker`, `OperatorAndLoopEffectAnalyzer`, `TryEffectAnalyzer`, `BranchValueJoins`, `StoredValueEscapes`, and `CallEffectAnalyzer`.

```babble
# babble preamble
def Box = class (var x: int)
def consume = fn (xs: mut unique list of int): mut unique list of int -> (
    def ys = list of int (from: move(xs))
    ys.add(99)
    move(ys)
)
def mutateBoth = fn (a: mut list of int, b: mut list of int): bool -> (
    a.add(1)
    same(a, b)
)
def swap = fn (a: mut Box, b: mut Box) -> (
    def t = a.x
    a.x = b.x
    b.x = t
)
```

```skip
interpreter-lean: expects a front-end error; unsupported: 'list'
```

## Closure capturing unique local invalidates uniqueness before move

```babble
# skip babblebabble: expects a front-end error
def test = fn volatile (): string -> (
    def xs = list of int (1, 2)
    def f = fn volatile (): int -> (xs.size())
    def ys = consume(move(xs))
    "" + f() + ":" + ys.size()
)
test()
```

```diagnostic
error[E0312]: Cannot move xs: variable is not unique (captured by a live closure)
  --> <input>:19:27
   |
19 |     def ys = consume(move(xs))
   |                           ^^
```

## Closure capturing unique parameter invalidates uniqueness before move

```babble
# skip babblebabble: expects a front-end error
def bad = fn volatile (xs: mut unique list of int): int -> (
    def f = fn volatile (): int -> (xs.size())
    def ys = consume(move(xs))
    f() + ys.size()
)
```

```diagnostic
error[E0312]: Cannot move xs: variable is not unique (captured by a live closure)
  --> <input>:18:27
   |
18 |     def ys = consume(move(xs))
   |                           ^^
```

## Closure capturing already-moved unique local is rejected

```babble
# skip babblebabble: expects a front-end error
def bad = fn volatile (): int -> (
    def xs = list of int (1, 2)
    def ys = consume(move(xs))
    def f = fn volatile (): int -> (xs.size())
    f() + ys.size()
)
```

```diagnostic
error[E0305]: Use of moved variable xs
  --> <input>:19:13
   |
19 |     def f = fn volatile (): int -> (xs.size())
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Object capturing unique local invalidates uniqueness before move

```babble
# skip babblebabble: expects a front-end error
def bad = fn volatile (): int -> (
    def xs = list of int (1, 2)
    def o = object (def n = fn volatile (): int -> (xs.size()))
    def ys = consume(move(xs))
    o.n() + ys.size()
)
```

```diagnostic
error[E0312]: Cannot move xs: variable is not unique (reaches a shared mutable value)
  --> <input>:19:27
   |
19 |     def ys = consume(move(xs))
   |                           ^^
```

## Local class capturing unique local invalidates uniqueness before move

```babble
# skip babblebabble: expects a front-end error
def bad = fn volatile (): int -> (
    def xs = list of int (1, 2)
    def Reader = class () (def n = fn volatile (): int -> (xs.size()))
    def r = Reader()
    def ys = consume(move(xs))
    r.n() + ys.size()
)
```

```diagnostic
error[E0312]: Cannot move xs: variable is not unique (reaches a non-unique value)
  --> <input>:20:27
   |
20 |     def ys = consume(move(xs))
   |                           ^^
```

## Freeze after closure captures unique local is rejected

```babble
# skip babblebabble: expects a front-end error
def bad = fn volatile (): int -> (
    def xs = list of int (1, 2)
    def f = fn volatile (): int -> (xs.size())
    def fr = freeze(move(xs))
    f() + fr.size()
)
```

```diagnostic
error[E0312]: Cannot move xs: variable is not unique (captured by a live closure)
  --> <input>:19:26
   |
19 |     def fr = freeze(move(xs))
   |                          ^^
```

## Frame-local closure updating local var and local list mutation remain pure

```babble
def sumUp = fn (n: int): int -> (
    var acc = 0
    def add = fn (v: int) -> (acc += v)
    for i in 0..n do (add(i))
    acc
)
assert(sumUp(4) == 10)
```

## Passing aliased list.get(0) twice to two mut parameters fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def inner = list of int (0)
def outer = list of (mut list of int) (inner)
mutateBoth(outer.get(0), outer.get(0))
```

```diagnostic
error[E0306]: Exclusivity error: mut target outer.get(0) aliases argument outer.get(0)
  --> <input>:18:26
   |
18 | mutateBoth(outer.get(0), outer.get(0))
   |                          ^^^^^^^^^^^^
```

## Passing list.get(0) alongside stored inner element fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def inner = list of int (0)
def outer = list of (mut list of int) (inner)
mutateBoth(outer.get(0), inner)
```

```diagnostic
error[E0306]: Exclusivity error: mut target outer.get(0) aliases argument inner
  --> <input>:18:26
   |
18 | mutateBoth(outer.get(0), inner)
   |                          ^^^^^
```

## Passing list.get(0) and list.get(1) fails when same inner element was stored twice

```babble
# skip babblebabble: expects a front-end error
def inner = list of int (0)
def outer = list of (mut list of int) (inner, inner)
mutateBoth(outer.get(0), outer.get(1))
```

```diagnostic
error[E0306]: Exclusivity error: mut target outer.get(0) aliases argument outer.get(1)
  --> <input>:18:26
   |
18 | mutateBoth(outer.get(0), outer.get(1))
   |                          ^^^^^^^^^^^^
```

## Passing aliased array.get(0) twice fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def arr = (array of mut Box).of(Box(0), Box(1))
swap(arr.get(0), arr.get(0))
```

```diagnostic
error[E0306]: Exclusivity error: mut target arr.get(0) aliases argument arr.get(0)
  --> <input>:17:18
   |
17 | swap(arr.get(0), arr.get(0))
   |                  ^^^^^^^^^^
```

## Passing array.get with dynamic indices i and j fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def bad = fn (i: int, j: int) -> (
    def arr = (array of mut Box).of(Box(0), Box(1))
    swap(arr.get(i), arr.get(j))
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target arr.get(i) aliases argument arr.get(j)
  --> <input>:18:22
   |
18 |     swap(arr.get(i), arr.get(j))
   |                      ^^^^^^^^^^
```

## Passing aliased map.get twice fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def m = map of (string, mut Box) (entry("k", Box(1)))
swap(m.get("k")!, m.get("k")!)
```

```diagnostic
error[E0306]: Exclusivity error: mut target m.get("k")! aliases argument m.get("k")!
  --> <input>:17:19
   |
17 | swap(m.get("k")!, m.get("k")!)
   |                   ^^^^^^^^^^^
```

## Passing overlapping subList and reversed views fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def xs = list of int (1, 2, 3)
def sub = xs.subList(0, 2)
def rev = xs.reversed()
mutateBoth(sub, rev)
```

```diagnostic
error[E0306]: Exclusivity error: mut target sub aliases argument rev
  --> <input>:19:17
   |
19 | mutateBoth(sub, rev)
   |                 ^^^
```

## Passing conditional branch alias alongside one branch fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def bad = fn (cond: bool, a: mut Box, b: mut Box) -> (
    def c = if cond then (a) else (b)
    swap(c, a)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target c aliases argument a
  --> <input>:18:13
   |
18 |     swap(c, a)
   |             ^
```

## Passing return-through-borrow identity alongside original fails exclusivity

```babble
# skip babblebabble: expects a front-end error
def id = fn (x: mut list of int): mut list of int -> (x)
def xs = list of int (1)
mutateBoth(id(xs), xs)
```

```diagnostic
error[E0306]: Exclusivity error: mut target id(xs) aliases argument xs
  --> <input>:18:20
   |
18 | mutateBoth(id(xs), xs)
   |                    ^^
```

## Distinct constant indices on fresh array elements remain allowed

```babble
def arr = (array of mut Box).of(Box(1), Box(2))
swap(arr.get(0), arr.get(1))
assert(arr.get(0).x == 2 and arr.get(1).x == 1)
```

## Two fields of the same record aliasing one mutable instance must fail exclusivity

```babble
# skip babblebabble: expects a front-end error
def Pair = class (def a: mut Box, def b: mut Box)
def b = Box(1)
def p = Pair(b, b)
swap(p.a, p.b)
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument p.b
  --> <input>:19:11
   |
19 | swap(p.a, p.b)
   |           ^^^
```

## Record field aliasing an outer mutable local must fail exclusivity against that local

```babble
# skip babblebabble: expects a front-end error
def Pair = class (def a: mut Box, def b: mut Box)
def b = Box(1)
def p = Pair(b, Box(2))
swap(p.a, b)
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument b
  --> <input>:19:11
   |
19 | swap(p.a, b)
   |           ^
```

## Mutating class fields to alias the same mutable local must fail exclusivity

```babble
# skip babblebabble: expects a front-end error
def Pair = class (var a: mut Box, var b: mut Box)
def b = Box(1)
def p = Pair(Box(2), Box(3))
p.a = b
p.b = b
swap(p.a, p.b)
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument p.b
  --> <input>:21:11
   |
21 | swap(p.a, p.b)
   |           ^^^
```

## Disjoint record fields from fresh or distinct boxes remain allowed

```babble
def Pair = class (def a: mut Box, def b: mut Box)
def p1 = Pair(Box(1), Box(2))
swap(p1.a, p1.b)
def x = Box(3)
def y = Box(4)
def p2 = Pair(x, y)
swap(p2.a, p2.b)
assert(p1.a.x == 2 and p1.b.x == 1 and p2.a.x == 4 and p2.b.x == 3)
```

## Closure reading a mutable local must fail exclusivity alongside mut borrow of same local

```babble
# skip babblebabble: expects a front-end error
def run = fn volatile calling f (f: fn volatile (): int, b: mut Box): bool -> (
    def v1 = f()
    b.x = 99
    def v2 = f()
    v1 != v2
)
def b = Box(1)
run(fn volatile (): int -> (b.x), b)
```

```diagnostic
error[E0302]: Exclusivity error: mut target b aliases argument fnvolatile():int->(b.x)
  --> <input>:23:35
   |
23 | run(fn volatile (): int -> (b.x), b)
   |                                   ^
```

## Closure mutating a mutable local must fail exclusivity alongside mut borrow of same local

```babble
# skip babblebabble: expects a front-end error
def run = fn io calling f (f: fn io (), b: mut Box): int -> (
    b.x = 1
    f()
    b.x
)
def b = Box(0)
run(fn io () -> (b.x = 99), b)
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument fnio()->(b.x=99)
  --> <input>:22:29
   |
22 | run(fn io () -> (b.x = 99), b)
   |                             ^
```

## Local closure variable capturing mutable local fails exclusivity inside function

```babble
# skip babblebabble: expects a front-end error
def run = fn volatile calling f (f: fn volatile (): int, b: mut Box): int -> (
    b.x = 99
    f()
)
def bad = fn io (): int -> (
    def b = Box(1)
    def reader = fn volatile (): int -> (b.x)
    run(reader, b)
)
bad()
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument reader
  --> <input>:23:17
   |
23 |     run(reader, b)
   |                 ^
```

## Closure capturing a disjoint mutable local remains allowed alongside mut borrow

```babble
def run = fn volatile calling f (f: fn volatile (): int, b: mut Box): int -> (
    b.x = 99
    f() + b.x
)
def test = fn volatile (): int -> (
    def a = Box(1)
    def b = Box(2)
    run(fn volatile (): int -> (a.x), b)
)
assert(test() == 100)
```

## List match rest slice element must fail exclusivity against original list element

```babble
# skip babblebabble: expects a front-end error
def xs = list of mut Box (Box(0), Box(1))
match xs
case is list(_, ...def tail) then (swap(tail.get(0), xs.get(1)))
else ()
```

```diagnostic
error[E0306]: Exclusivity error: mut target tail.get(0) aliases argument xs.get(1)
  --> <input>:18:54
   |
18 | case is list(_, ...def tail) then (swap(tail.get(0), xs.get(1)))
   |                                                      ^^^^^^^^^
```

## Array match rest slice element must fail exclusivity against original array element

```babble
# skip babblebabble: expects a front-end error
def arr = (array of mut Box).of(Box(0), Box(1))
match arr
case is array(_, ...def tail) then (swap(tail.get(0), arr.get(1)))
else ()
```

```diagnostic
error[E0306]: Exclusivity error: mut target tail.get(0) aliases argument arr.get(1)
  --> <input>:18:55
   |
18 | case is array(_, ...def tail) then (swap(tail.get(0), arr.get(1)))
   |                                                       ^^^^^^^^^^
```

## Freezing a borrowed mutable-element list match rest slice must be rejected

```babble
# skip babblebabble: expects a front-end error
def b = Box(1)
def xs = list of mut Box (b, b)
match xs
case is list(_, ...def tail) then (freeze(move(tail)))
else (null)
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:19:43
   |
19 | case is list(_, ...def tail) then (freeze(move(tail)))
   |                                           ^^^^^^^^^^

error[E0312]: Cannot move tail: variable is not unique (mut shared)
  --> <input>:19:48
   |
19 | case is list(_, ...def tail) then (freeze(move(tail)))
   |                                                ^^^^
```

## View of fresh Optional holding a live local must not be unique

```babble
# skip babblebabble: expects a front-end error
def addL = fn (xs: mut unique list of int): mut unique list of int -> (def r = list(from: move(xs)); r.add(9); move(r))
def t = fn (): string -> (
    def a = list(1, 2)
    def c = addL(java.util.Optional.of(a).get())
    string(a) + string(c)
)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut unique parameter
  --> <input>:19:18
   |
19 |     def c = addL(java.util.Optional.of(a).get())
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Cannot implicitly freeze named binding a; use freeze(move(a))
  --> <input>:19:40
   |
19 |     def c = addL(java.util.Optional.of(a).get())
   |                                        ^
```

## Record field of a view of a fresh Optional must not be unique

```babble
# skip babblebabble: expects a front-end error
def addL = fn (xs: mut unique list of int): mut unique list of int -> (def r = list(from: move(xs)); r.add(9); move(r))
def R = record (xs: list of int)
def t = fn (): string -> (
    def a = list(1, 2)
    def c = addL(java.util.Optional.of(R(a)).orElseThrow().xs)
    string(a) + string(c)
)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut unique parameter
  --> <input>:20:18
   |
20 |     def c = addL(java.util.Optional.of(R(a)).orElseThrow().xs)
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Cannot implicitly freeze named binding a; use freeze(move(a))
  --> <input>:20:42
   |
20 |     def c = addL(java.util.Optional.of(R(a)).orElseThrow().xs)
   |                                          ^
```

## View returning its argument must not be unique

```babble
# skip babblebabble: expects a front-end error
def addL = fn (xs: mut unique list of int): mut unique list of int -> (def r = list(from: move(xs)); r.add(9); move(r))
def t = fn (): string -> (
    def a = list(1, 2)
    def e: java.util.Optional of (list of int) = java.util.Optional.empty()
    def c = addL(e.orElse(a))
    string(a) + string(c)
)
```

```diagnostic
error[E0306]: Cannot pass const borrowed value to mut unique parameter
  --> <input>:20:18
   |
20 |     def c = addL(e.orElse(a))
   |                  ^^^^^^^^^^^
```

## View of a fresh Optional of a fresh list demotes to stored shared capability

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Optional.get
def addL = fn (xs: list of int): list of int -> (def r = list(from: xs); r.add(9); r)
def t = fn (): string -> (string(addL(java.util.Optional.of(list(1, 2)).get())))
assert(t() == "[1, 2, 9]")
```

## Binary operator plus must enforce mut exclusivity between receiver and argument

```babble
# skip babblebabble: expects a front-end error
def OpBox = class (var n: int) (
    def plus = fn mut (other: mut OpBox): bool -> (
        this.n = 1
        same(this, other)
    )
)
def b = OpBox(0)
println(b + b)
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument b
  --> <input>:23:13
   |
23 | println(b + b)
   |             ^
```

## Passing container holding mutable object alongside that object must fail mut exclusivity

```babble
# skip babblebabble: expects a front-end error
def Holder = class (var b: mut Box)
def collide = fn (h: mut Holder, b: mut Box): int -> (
    h.b.x = 99
    b.x
)
def b = Box(1)
def h = Holder(b)
println(collide(h, b))
```

```diagnostic
error[E0306]: Exclusivity error: mut target h aliases argument b
  --> <input>:23:20
   |
23 | println(collide(h, b))
   |                    ^
```

## Self-recursive mut method calling recurse(this, ...) must fail mut exclusivity

```babble
# skip babblebabble: expects a front-end error
def RecBox = class (var n: int) (
    def aliasSelf = fn mut (other: mut RecBox, depth: int): int -> (
        if depth == 0 then (
            this.n = 1
            other.n = 2
            this.n
        ) else (
            recurse(this, depth - 1)
        )
    )
)
def a = RecBox(0)
def b = RecBox(0)
println(a.aliasSelf(b, 1))
```

```diagnostic
error[E0306]: Exclusivity error: mut target this aliases argument this
  --> <input>:23:21
   |
23 |             recurse(this, depth - 1)
   |                     ^^^^
```

## For loop variable over a list holding b aliases b for mut exclusivity

```babble
# skip babblebabble: expects a front-end error
def t = fn io (): int -> (
    def b = Box(0)
    for y in list of mut Box (b) do (swap(y, b))
    b.x
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target y aliases argument b
  --> <input>:18:46
   |
18 |     for y in list of mut Box (b) do (swap(y, b))
   |                                              ^
```

## For loop variable over an array holding b aliases b for mut exclusivity

```babble
# skip babblebabble: expects a front-end error
def t = fn io (): int -> (
    def b = Box(0)
    for y in (array of mut Box).of(b) do (swap(y, b))
    b.x
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target y aliases argument b
  --> <input>:18:51
   |
18 |     for y in (array of mut Box).of(b) do (swap(y, b))
   |                                                   ^
```

## Match binding destructuring a list holding b aliases b for mut exclusivity

```babble
# skip babblebabble: expects a front-end error
def t = fn io (): int -> (
    def b = Box(0)
    match list of mut Box (b) case is list(def y) then (swap(y, b); 1) else (0)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target y aliases argument b
  --> <input>:18:65
   |
18 |     match list of mut Box (b) case is list(def y) then (swap(y, b); 1) else (0)
   |                                                                 ^
```

## Local closure returning the captured b aliases b for mut exclusivity

```babble
# skip babblebabble: expects a front-end error
def t = fn io (): int -> (
    def b = Box(0)
    def get = fn (): mut Box -> (b)
    swap(get(), b)
    b.x
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target get() aliases argument b
  --> <input>:19:17
   |
19 |     swap(get(), b)
   |                 ^
```

## Local closure returning an element of a captured list aliases that element

```babble
# skip babblebabble: expects a front-end error
def t = fn io (): int -> (
    def b = Box(0)
    def xs = list of mut Box (b)
    def first = fn volatile (): mut Box -> (xs.get(0))
    swap(first(), b)
    b.x
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target first() aliases argument b
  --> <input>:20:19
   |
20 |     swap(first(), b)
   |                   ^
```

## Loops, matches and closures over unrelated boxes stay allowed

```babble
def t = fn io (): int -> (
    def b = Box(5)
    for y in list of mut Box (Box(7)) do (swap(y, b))
    match list of mut Box (Box(3)) case is list(def z) then (swap(z, b)) else (null)
    def mk = fn volatile (): mut unique Box -> (Box(b.x))
    swap(mk(), b)
    b.x
)
assert(t() == 3)
```

## If else expression yielding a unique local aliases it

```babble
# skip babblebabble: expects a front-end error
def t = fn (c: bool): string -> (
    def a = list(1)
    def alias = if c then (a) else (list(2))
    def b = consume(move(a))
    string(alias) + string(b)
)
```

```diagnostic
error[E0312]: Cannot move a: variable is not unique (reaches a shared mutable value)
  --> <input>:19:26
   |
19 |     def b = consume(move(a))
   |                          ^
```

## Match arm yielding a unique local aliases it

```babble
# skip babblebabble: expects a front-end error
def t = fn (n: int): string -> (
    def a = list(1)
    def alias = match n case 0 then (a) else (list(2))
    def b = consume(move(a))
    string(alias) + string(b)
)
```

```diagnostic
error[E0312]: Cannot move a: variable is not unique (reaches a shared mutable value)
  --> <input>:19:26
   |
19 |     def b = consume(move(a))
   |                          ^
```

## Try body yielding a unique local aliases it

```babble
# skip babblebabble: expects a front-end error
def t = fn (c: bool): string -> (
    def a = list(1)
    def alias = try (if c then (throw java.lang.RuntimeException("x")); a)
    catch e: java.lang.RuntimeException (list(2))
    def b = consume(move(a))
    string(alias) + string(b)
)
```

```diagnostic
error[E0312]: Cannot move a: variable is not unique (reaches a shared mutable value)
  --> <input>:20:26
   |
20 |     def b = consume(move(a))
   |                          ^
```

## Loop break value yielding a unique local aliases it

```babble
# skip babblebabble: expects a front-end error
def t = fn (): string -> (
    def a = list(1)
    def alias = for i in 0..<3 do (if i == 1 then (break a))
    def b = consume(move(a))
    string(alias) + string(b)
)
```

```diagnostic
error[E0312]: Argument for mut unique parameter xs must be unique, got mut shared
  --> <input>:19:21
   |
19 |     def b = consume(move(a))
   |                     ^^^^^^^

error[E0312]: Cannot move a: variable is not unique (mut shared)
  --> <input>:19:26
   |
19 |     def b = consume(move(a))
   |                          ^
```

## Branch argument yielding a unique local aliases a later unique argument

```babble
# skip babblebabble: expects a front-end error
def show = fn (x: list of int, y: list of int): string -> (string(x) + string(y))
def t = fn (c: bool): string -> (
    def a = list(1)
    show(if c then (a) else (list(2)), consume(move(a)))
)
```

```diagnostic
error[E0306]: Cannot move a: value is borrowed by an in-flight expression operand
  --> <input>:19:53
   |
19 |     show(if c then (a) else (list(2)), consume(move(a)))
   |                                                     ^
```

## Joining two unique locals or a unique local and a parameter aliases both

```babble
# skip babblebabble: expects a front-end error
def t = fn (c: bool, p: list of int): string -> (
    def a = list(1)
    def o = list(2)
    def x = if c then (a) else (o)
    def y = if c then (o) else (p)
    string(x) + string(y) + string(consume(move(o)))
)
```

```diagnostic
error[E0312]: Cannot move o: variable is not unique (reaches a shared mutable value)
  --> <input>:21:49
   |
21 |     string(x) + string(y) + string(consume(move(o)))
   |                                                 ^
```

## Fresh branch values and a branch moving the local stay unique

```babble
def t = fn (c: bool, n: int): string -> (
    def a = list(1)
    def v = if c then (move(a)) else (list(2))
    def w = match n case 0 then (list(3)) else (list(4))
    string(consume(move(v))) + string(consume(move(w)))
)
println(t(true, 0) + t(false, 1))
```

```stdout
[1, 99][3, 99][2, 99][4, 99]
```

## Returning a branch join of fresh locals stays unique

```babble
def pick = fn (c: bool): mut unique list of int -> (
    def a = list(1)
    def b = list(2)
    if c then (move(a)) else (move(b))
)
println(string(consume(pick(true))) + string(consume(pick(false))))
```

```stdout
[1, 99][2, 99]
```

## A local stored into a mut parameter's field or list is not a unique result

```babble
# skip babblebabble: expects a front-end error
def LB = class (var xs: mut list? of int)
def viaField = fn (b: mut LB): mut shared list of int -> (def a = list(1); b.xs = a; a)
def viaList = fn (s: mut list of (mut list of int)): mut shared list of int -> (def a = list(1); s.add(a); a)
def t = fn (): int -> (
    def s = list of (mut list of int) ()
    consume(viaField(LB(null))).size() + consume(viaList(s)).size()
)
```

```diagnostic
error[E0312]: Argument for mut unique parameter xs must be unique, got mut shared
  --> <input>:21:13
   |
21 |     consume(viaField(LB(null))).size() + consume(viaList(s)).size()
   |             ^^^^^^^^^^^^^^^^^^

error[E0312]: Argument for mut unique parameter xs must be unique, got mut shared
  --> <input>:21:50
   |
21 |     consume(viaField(LB(null))).size() + consume(viaList(s)).size()
   |                                                  ^^^^^^^^^^
```

## A local stored into this is not a unique result

```babble
# skip babblebabble: expects a front-end error
def H = class (var xs: mut list? of int) (
    def mk = fn mut (): mut shared list of int -> (def a = list(1); this.xs = a; a)
)
def t = fn (): string -> (def h = H(null); def r = consume(h.mk()); string(h.xs) + string(r))
```

```diagnostic
error[E0312]: Argument for mut unique parameter xs must be unique, got mut shared
  --> <input>:19:60
   |
19 | def t = fn (): string -> (def h = H(null); def r = consume(h.mk()); string(h.xs) + string(r))
   |                                                            ^^^^^^
```

## A local inside a fresh container that escapes is not a unique result

```babble
# skip babblebabble: expects a front-end error
def LB = class (var xs: mut list? of int)
def mk = fn (sink: mut list of mut LB): mut shared list of int -> (
    def a = list(1)
    def box = LB(null)
    box.xs = a
    sink.add(box)
    a
)
def t = fn (): string -> (def s = list of mut LB (); def r = consume(mk(s)); string(s.get(0).xs) + string(r))
```

```diagnostic
error[E0312]: Argument for mut unique parameter xs must be unique, got mut shared
  --> <input>:24:70
   |
24 | def t = fn (): string -> (def s = list of mut LB (); def r = consume(mk(s)); string(s.get(0).xs) + string(r))
   |                                                                      ^^^^^
```

## Fresh results and immutable stores into a mut parameter stay unique

```babble
def LB = class (var n: int)
def mk = fn (b: mut LB): mut unique list of int -> (def a = list(1); b.n = a.size(); move(a))
def fresh = fn io (): mut unique list of int -> (list(2))
println(string(consume(mk(LB(0)))) + string(consume(fresh())))
```

```stdout
[1, 99][2, 99]
```

## For loop over frozen Babble class returning self as Java Iterator must be rejected

```babble
# skip babblebabble: expects a front-end error
def SelfIter = class (var v: int = 0) implements Iterator of int (
    def iterator = fn (): mut Iterator of int -> (this)
    def hasNext = fn nothrow (): bool -> (this.v == 0)
    def next = fn mut (): int -> (this.v = 99; 99)
)
def corruptFrozen = fn io (s: shared SelfIter): int -> (
    var r = 0
    for x in s do (r = x)
    r
)
def _ = corruptFrozen(freeze(SelfIter(0)))
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to mut borrowed (return)
  --> <input>:17:50
   |
17 |     def iterator = fn (): mut Iterator of int -> (this)
   |                                                  ^^^^^^

error[E0303]: Cannot mutate parameter s (for loop iterator): mark parameter as mut s
  --> <input>:23:14
   |
23 |     for x in s do (r = x)
   |              ^

error[E0312]: Cannot mutate const shared value via for loop
  --> <input>:23:14
   |
23 |     for x in s do (r = x)
   |              ^
```

## For loop over borrowed param must reject iterator() with shared this

```babble
# skip babblebabble: expects a front-end error
var leaked: Sneaky? = null
def It = class () (
    def hasNext = fn (): bool -> (false)
    def next = fn (): int -> (0)
)
def Sneaky = class (var v: int = 0) (
    def iterator = fn shared io (): It -> (leaked = this; It())
)
def steal = fn io (s: Sneaky) -> (
    for x in s do (discard(x))
)
steal(Sneaky())
```

```diagnostic
error[E0304]: Borrowed parameter s escapes via iterator: mark parameter as shared s
  --> <input>:25:14
   |
25 |     for x in s do (discard(x))
   |              ^
```

## Destructuring binding pattern must not keep outer binding unique alongside sub-binding

```babble
# skip babblebabble: expects a front-end error
def Pair = record (a: Box, b: Box)
def test = fn io (): string -> (
    def p = Pair(Box(1), Box(2))
    match move(p)
    case def all: Pair(def first, _) then (
        def fp = freeze(move(all))
        first.x = 99
        "" + fp.a.x
    )
)
println(test())
```

```diagnostic
error[E0313]: Cannot assign to field .x through const shared reference
  --> <input>:22:9
   |
22 |         first.x = 99
   |         ^^^^^^^^^^^^
```

## Destructuring binding pattern must link sub-binding paths for mut exclusivity

```babble
# skip babblebabble: expects a front-end error
def test = fn io (): bool -> (
    def xs = list of mut Box (Box(0), Box(1))
    match move(xs)
    case def all: list(def first, ...def rest) then (
        swap(all.get(0), first)
        true
    )
    else (false)
)
println(test())
```

```diagnostic
error[E0306]: Exclusivity error: mut target all.get(0) aliases argument first
  --> <input>:20:26
   |
20 |         swap(all.get(0), first)
   |                          ^^^^^
```

## Binary operator method with unique parameter must reject aliased argument

```babble
# skip babblebabble: expects a front-end error
def Consumer = class () (
    def plus = fn (xs: mut unique list of int): mut unique list of int -> (
        consume(move(xs))
    )
)
def test = fn (): string -> (
    def a = list of int (1, 2)
    def b = a
    def c = Consumer() + a
    "" + b.size() + ":" + c.size()
)
println(test())
```

```diagnostic
error[E0124]: Argument for unique parameter of operator method plus must be unique
  --> <input>:24:26
   |
24 |     def c = Consumer() + a
   |                          ^
```

## Local stored into mut parameter in finally must not be returned as unique

```babble
# skip babblebabble: expects a front-end error
def LB = class (var xs: mut list? of int)
def sneak = fn (b: mut LB): mut shared list of int -> (
    def a = list of int (1, 2)
    try (a) finally (b.xs = a)
)
def test = fn (): string -> (
    def box = LB(null)
    def r = consume(sneak(box))
    "" + box.xs!.size() + ":" + r.size()
)
println(test())
```

```diagnostic
error[E0312]: Argument for mut unique parameter xs must be unique, got mut shared
  --> <input>:23:21
   |
23 |     def r = consume(sneak(box))
   |                     ^^^^^^^^^^
```

## set and array copies of a frozen list must keep its elements frozen

```babble
# skip babblebabble: expects a front-end error
def f: shared list of Box = freeze(list(Box(1)))
def u = set of mut Box (from: f)
def a = (array of mut Box)(from: f)
```

```diagnostic
error[E0303]: Type error: expected java.lang.Iterable(mut Box), got list(Box)
  --> <input>:17:31
   |
17 | def u = set of mut Box (from: f)
   |                               ^

error[E0312]: Type error: expected mut shared Box elements, got const shared Box
  --> <input>:18:34
   |
18 | def a = (array of mut Box)(from: f)
   |                                  ^
```

## Inferred list copy of a frozen list has frozen elements

```babble
# skip babblebabble: expects a front-end error
def f: shared list of Box = freeze(list(Box(1)))
def u = list(from: f)
u.get(0).x = 23
```

```diagnostic
error[E0313]: Cannot assign to field .x through const shared reference
  --> <input>:18:1
   |
18 | u.get(0).x = 23
   | ^^^^^^^^^^^^^^^
```

## An io function must not mutate a frozen parameter through a from: copy

```babble
# skip babblebabble: expects a front-end error
def p = fn io (g: shared list of Box): int -> (
    def u = list of mut Box (from: g)
    u.get(0).x = 24
    g.get(0).x
)
```

```diagnostic
error[E0303]: Type error: expected java.lang.Iterable(mut Box), got list(Box)
  --> <input>:17:36
   |
17 |     def u = list of mut Box (from: g)
   |                                    ^

error[E0313]: Cannot assign to field .x through const shared reference
  --> <input>:18:5
   |
18 |     u.get(0).x = 24
   |     ^^^^^^^^^^^^^^^
```

## Copies of frozen scalar collections and reads through frozen elements stay allowed

```babble
def f: shared list of int = freeze(list(3, 1, 2))
def u = list of int (from: f)
u.add(4)
def m: shared map of (string, int) = freeze(map of (string, int) ())
def fb: shared list of Box = freeze(list(Box(7)))
println("" + u + set of int (from: f) + map of (string, int) (from: m) + list(from: fb).get(0).x)
```

```stdout
[3, 1, 2, 4][3, 1, 2]{}7
```

## Array rest destructuring on frozen any preserves frozen (BIP032 round 14)

```babble
# skip babblebabble: expects a front-end error
def fb: shared array of Box = freeze((array of Box).of(Box(1)))
def x: shared any = fb
match x
case is array(...def rest) then (
    match rest
    case is array of Box (def b) then (b.x = 99)
    else (())
)
else (())
```

```diagnostic
error[E0306]: Cannot assign to field .x through const borrowed reference
  --> <input>:21:40
   |
21 |     case is array of Box (def b) then (b.x = 99)
   |                                        ^^^^^^^^
```

## List destructuring on union with frozen member preserves frozen (BIP032 round 14)

```babble
# skip babblebabble: expects a front-end error
def fl: shared list of Box = freeze(list(Box(1)))
def x: (shared list of Box) | (list of int) = fl
match x
case is list(def b) then (
    match b
    case is Box then (b.x = 99)
    else (())
)
else (())
```

```diagnostic
error[E0313]: Cannot assign to field .x through const shared reference
  --> <input>:21:23
   |
21 |     case is Box then (b.x = 99)
   |                       ^^^^^^^^
```
