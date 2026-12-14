# Unique ownership, move, freeze, frozen receivers/arguments, and reachability widening

References: `BIP007` (effects & ownership), `BIP027` (`CallEffectAnalyzer`, `EffectBodyWalker`, `Reachability`).

```babble
;; babble preamble
def Box = class (var v: int) (
    def inc = fn mut (): int -> ( this.v += 1; this.v )
    def self = fn (): Box -> ( this )
    def bumpSelf = fn mut (): Box -> ( this.v += 1; this )
)
def Holder = class (var child: mut Box?) (
    def link = fn mut (n: mut shared Box): int -> ( this.child = n; n.v )
    def bumpChild = fn mut () -> ( def c = this.child; if c != null then ( c.v += 1 ) )
)
def Pair = class (def a: mut Box, def b: mut Box) ()
def Node = class (def x: mut Box, def y: mut Box) ()
def Root = class (def a: mut Node) ()
def consumeBox = fn (b: mut unique Box): int -> ( b.v )
```

## Move rejects borrowed parameter

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (b: Box): Box -> ( move(b) )
```

```error
Cannot move borrowed parameter b
```

## Move rejects non-unique aliased local

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): Box -> ( def a = Box(1); def b = a; discard(a); move(b) )
```

```error
Cannot move b: variable is not unique (mut shared)
```

## Move rejects already-moved local

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): Box -> ( def b = Box(1); def c = move(b); discard(c); move(b) )
```

```error
Use of moved variable b
```

## Freeze rejects already-moved local

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def b = Box(1); def c = move(b); discard(c); freeze(move(b)) )
```

```error
Use of moved variable b
```

## Freeze on deeply immutable scalar and null succeeds

```babble
;; skip interpreter-lean: stuck: No such name: freeze
def f = fn (): int -> (
    def a = freeze(42)
    def n: shared Box? = freeze(null)
    if n == null then ( a ) else ( 0 )
)
assert(f() == 42)
```

## Freeze consumes unique parameter so later read is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (b: mut unique Box): int -> ( def fb = freeze(move(b)); fb.v + b.v )
```

```error
Use of moved variable b
```

## Freeze rejects borrowed parameter even after local reassignment

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (var b: Box): shared Box -> ( b = Box(1); freeze(move(b)) )
```

```error
Cannot move borrowed parameter b
```

## Reading moved unique parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (b: mut unique Box): int -> ( def c = move(b); b.v + c.v )
```

```error
Use of moved variable b
```

## Compound assignment on moved local with operator plus is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Counter = class (var n: int) (
    def plus = fn (d: int): mut unique Counter -> ( Counter(this.n + d) )
)
def f = fn (): mut unique Counter -> ( var c = Counter(1); def d = move(c); c += 1; move(d) )
```

```error
Use of moved variable c
```

## Passing unique local directly to Babble unique parameter moves it

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> ( def b = Box(1); def n = consumeBox(move(b)); n + b.v )
```

```error
Use of moved variable b
```

## Passing frozen value to Babble unique parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (fb: shared Box): int -> ( consumeBox(fb) )
```

```error
Cannot pass const shared value to mut unique parameter
```

## Passing non-unique parameter to Babble unique parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (b: Box): int -> ( consumeBox(b) )
```

```error
Borrowed parameter b escapes via call to consumeBox: mark parameter as shared b
```

## Passing rebound borrowed parameter to Babble unique parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (var b: Box): int -> ( b = Box(1); consumeBox(move(b)) )
```

```error
Cannot pass const borrowed value to mut unique parameter
```

## Generic unique parameter accepts deeply immutable scalar

```babble
def take of T = fn (x: unique T): T -> ( x )
assert(take(7) == 7)
assert(consumeBox(Box(9)) == 9)
```

## Passing already-moved local to Babble unique parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> ( def b = Box(1); def c = move(b); discard(c); consumeBox(move(b)) )
```

```error
Use of moved variable b
```

## Calling mut Babble method on frozen receiver is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (fb: shared Box): int -> ( fb.inc() )
```

```error
Cannot call mut method on const shared value
```

## Calling shared Babble method on frozen receiver is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Leaker = class (var v: int) (
    def leak = fn io mut shared (): mut shared Leaker -> ( this )
)
def f = fn io (fl: shared Leaker): Leaker -> ( fl.leak() )
```

```error
Cannot call mut method on const shared value
```

## Calling shared Babble method on unique local demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Leaker = class (var v: int) (
    def leak = fn io mut shared (): mut shared Leaker -> ( this )
)
def f = fn io (): shared Leaker -> ( def x = Leaker(1); discard(x.leak()); freeze(move(x)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Calling mut method on union containing frozen is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (x: shared Box | Box): int -> ( x.inc() )
```

```error
Cannot call mut method on const shared value
```

## Calling mut Java method on frozen list receiver is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (xs: shared list of int) -> ( xs.add(1) )
```

```error
Cannot call mut method add on const shared value
```

## Calling io Java method on frozen receiver is rejected

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
axiom java.lang.StringBuilder.capacity: fn io (): int
def f = fn io (sb: shared java.lang.StringBuilder): int -> ( sb.capacity() )
```

```error
# error regex
Cannot call .*method capacity on const shared value
```

## Calling pure Java method on frozen receiver is allowed

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'axiom'
;; skip compiler-wasm-o0: not portable: java.lang.StringBuilder.capacity
;; skip native, compiler-wasm-o1, compiler-wasm-o2: not portable: java.lang.StringBuilder
axiom java.lang.StringBuilder.new: fn pure fresh (s: string!)
axiom java.lang.StringBuilder.capacity: fn shared pure (): int
def f = fn (sb: shared java.lang.StringBuilder): int -> ( sb.capacity() )
def mk = fn (): unique java.lang.StringBuilder -> ( def sb = java.lang.StringBuilder("ab"); freeze(move(sb)) )
assert(f(mk()) >= 2)
```

## Passing frozen list to mut Java parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
axiom java.util.Collections.reverse: fn (l: mut (java.util.List of any!)!): null
def f = fn io (xs: shared list of int) -> ( java.util.Collections.reverse(xs) )
```

```error
Cannot pass const shared value to mut borrowed parameter
```

## Passing frozen value to unique Java parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
axiom java.util.Collections.reverse: fn (l: mut unique (java.util.List of any!)!): null
def f = fn io (xs: shared list of int) -> ( java.util.Collections.reverse(xs) )
```

```error
Cannot pass const shared value to mut unique parameter
```

## Passing frozen element to non-borrow Java parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (xs: mut list of mut Box, fb: shared Box) -> ( xs.add(fb) )
```

```error
Cannot pass const shared value to mut shared parameter
```

## Passing non-unique parameter to unique Java parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
axiom java.util.Objects.requireNonNull: fn of T (obj: mut unique T): T
def f = fn (b: Box): Box -> ( java.util.Objects.requireNonNull(b) )
```

```error
Borrowed parameter b escapes via Java call argument: mark parameter as shared b
```

## Passing live unique local to unique Java parameter moves it

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
axiom java.util.Objects.requireNonNull: fn of T (obj: mut unique T): T
def f = fn (): int -> ( def b = Box(1); def r = java.util.Objects.requireNonNull(move(b)); r.v + b.v )
```

```error
Use of moved variable b
```

## Passing rebound borrowed parameter to unique Java parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
axiom java.util.Objects.requireNonNull: fn of T (obj: mut unique T): T
def f = fn (var b: Box): Box -> ( b = Box(1); java.util.Objects.requireNonNull(move(b)) )
```

```error
Cannot pass const borrowed value to mut unique parameter
```

## Unique Java parameter accepts fresh allocation, scalar, and frozen hashCode

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'axiom'
;; skip wasm, native: not portable: java.util.Objects.requireNonNull
axiom java.util.Objects.requireNonNull: fn of T (obj: mut unique T): T
def ok = fn volatile (): int -> (
    def b = java.util.Objects.requireNonNull(Box(5))
    def n = java.util.Objects.requireNonNull(7)
    def fb = freeze(Box(2))
    assert(java.util.Objects.hashCode(fb) != 0)
    b.v + n
)
assert(ok() == 12)
```

## Passing already-moved local to unique Java parameter is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
axiom java.util.Objects.requireNonNull: fn of T (obj: mut unique T): T
def f = fn (): Box -> ( def b = Box(1); def c = move(b); discard(c); java.util.Objects.requireNonNull(move(b)) )
```

```error
Use of moved variable b
```

## Storing unique local into Java list demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def xs = list of mut Box (); def b = Box(1); xs.add(b); freeze(move(b)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Storing unique local into list literal, entry, array.of, and array.set demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f1 = fn (): shared Box -> ( def b = Box(1); def xs = list of mut Box (b); discard(xs); freeze(move(b)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Storing unique local into entry demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def b = Box(1); def e = (entry of (string, mut Box))("k", b); discard(e); freeze(move(b)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Storing unique local into array.of demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def b = Box(1); def a = (array of mut Box).of(b); discard(a); freeze(move(b)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Storing unique local into array.set demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> (
    def a = (array of mut Box?)(1)
    def b = Box(1)
    a.set(0, b)
    freeze(move(b))
)
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Storing into local fresh container absorbs element provenance without escaping

```babble
;; skip interpreter-lean: stuck: No such name: freeze
def f = fn (b: mut shared Box): int -> (
    def h = Holder(null); h.child = b; def c = h.child
    def h2 = Holder(null); def n = h2.link(b)
    def h3 = Holder(null); h3.child = Box(3); def fh = freeze(move(h3)); def c3 = fh.child
    (if c != null then ( c.v ) else ( 0 )) + n + (if c3 != null then ( c3.v ) else ( 0 ))
)
assert(f(Box(4)) == 11)
```

## Storing unique local into local fresh container demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def h = Holder(null); def b = Box(1); h.child = b; freeze(move(b)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Local fresh container mut method with extra mut parameter stores normally

```babble
def Linker = class (var child: Box?) (
    def linkMut = fn mut (n: shared Box, other: mut Box): int -> ( this.child = n; other.v += 1; n.v )
)
def f = fn (b: shared Box, o: mut Box): int -> ( def l = Linker(null); l.linkMut(b, o) )
def o = Box(1)
assert(f(Box(5), o) == 5 and o.v == 2)
```

## Deep mutation on local fresh container holding borrowed element detects parameter mutation

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (b: Box) -> ( def h = Holder(null); h.child = b; h.bumpChild() )
```

```error
Cannot transfer const borrowed to mut shared (field .child)
```

## Constructors: body field store and unique parameter store

```babble
;; skip interpreter-lean: stuck: No such name: move
def Wrap = class (b: shared Box) ( var slot: Box? = null; init ( this.slot = b ) )
def WrapU = class (u: mut unique Box) ( var slot: mut Box? = null; init ( this.slot = move(u) ) )
def WrapUField = class (u: mut unique Box) ( def slot: mut Box = move(u) )
def w = WrapU(Box(2)); def wf = WrapUField(Box(3)); def w2 = Wrap(Box(1))
assert(wf.slot.v == 3 and w.slot != null and w2.slot != null)
```

## Constructors: non-stored borrowed parameter and non-hermetic constructor

```babble
def ReadOnly = class (b: Box) ( var v: int = b.v )
def Loud = class (def b: Box) ( init io ( println(this.b.v) ) )
def f = fn (b: Box): int -> ( ReadOnly(b).v )
def g = fn io (b: shared Box): int -> ( Loud(b).b.v )
assert(f(Box(4)) == 4 and g(Box(5)) == 5)
```

```stdout
5
```

## Passing unique local to storing constructor demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def b = Box(1); def h = Holder(b); discard(h); freeze(move(b)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Self-assignment this.next = this is allowed without shared

```babble
;; skip interpreter-lean: stuck: No such name: same
def Chain = class (var next: mut Chain?) (
    def cycle = fn mut shared () -> ( this.next = this )
)
def c = Chain(null)
c.cycle()
assert(same(c.next, c))
```

## Escaping this into parameter field requires shared

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Chain = class (var next: mut Chain?) (
    def attach = fn mut (p: mut Chain) -> ( p.next = this )
)
```

```error
Borrowed this escapes via field .next: mark function as shared
```

## Inline object storing unique local demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def u = Box(1); def o = object ( def b: mut Box = u ); discard(o); freeze(move(u)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Frame-local closure assigning unique local to outer local demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> (
    var slot: mut shared Box? = null
    def h = fn (): shared Box -> ( def u = Box(1); slot = u; freeze(move(u)) )
    h()
)
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Assigning unique local to global variable demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
var gSlot: mut Box? = null
def f = fn io (): shared Box -> ( def u = Box(1); gSlot = u; freeze(move(u)) )
```

```error
Cannot move u: variable is not unique (reaches a shared mutable value)
```

## Assigning unique local to static class field demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Cache = class () () static (
    private var slot: mut Box? = null
    def f = fn io (): shared Box -> ( def u = Box(1); this.slot = u; freeze(move(u)) )
)
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Escaped closure capturing unique local demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def makeReader = fn (flag: bool): fn (): int -> (
    def u = Box(1)
    def cap = u
    if flag then ( discard(freeze(move(u))) )
    fn (): int -> ( cap.v )
)
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Throwing unique local caught locally or conditionally escaping demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def ErrBox = class (var v: int) ()
def f = fn (): shared ErrBox -> (
    def u = ErrBox(1)
    try ( throw u ) catch e: ErrBox then ( discard(e) )
    freeze(move(u))
)
```

```error
Cannot move u: variable is not unique (reaches a shared mutable value)
```

## Conditionally throwing unique local out of function demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def ErrBox = class (var v: int) ()
def f = fn (flag: bool): shared ErrBox -> (
    def u = ErrBox(1)
    if flag then ( throw u )
    freeze(move(u))
)
```

```error
Cannot move u: variable is not unique (reaches a shared mutable value)
```

## Early return moves unique local and discarded self-returning call preserves uniqueness

```babble
;; skip interpreter-lean: stuck: No such name: move
def mk = fn (): mut unique Box -> ( def u = Box(5); return move(u) )
def ok = fn (): shared Box -> ( def b = Box(1); b.bumpSelf(); freeze(move(b)) )
assert(mk().v == 5 and ok().v == 2)
```

## Used self-returning call on unique local demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): shared Box -> ( def b = Box(1); def a = b.self(); discard(a); freeze(move(b)) )
```

```error
Cannot move b: variable is not unique (reaches a shared mutable value)
```

## Copied spread of unique local into shared rest parameter demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def sink = fn (items: mut shared Box...): int -> ( var n = 0; for x in items then ( n += 1 ); n )
def f = fn (): shared list of mut Box -> ( def xs = list of mut Box (Box(1)); discard(sink(...xs)); freeze(move(xs)) )
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Copied spread of unique local into returned rest parameter demotes uniqueness

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def idRest = fn (items: Box...): java.lang.Iterable of Box -> ( items )
def f = fn (): shared list of Box -> ( def xs = list(Box(1)); def ys = idRest(...xs); discard(ys); freeze(move(xs)) )
```

```error
Cannot move xs: variable is not unique (reaches a shared mutable value)
```

## Fresh rvalue spread into rest parameter succeeds

```babble
;; skip interpreter-lean: unsupported: variadic parameters
def sink = fn (items: shared Box...): int -> ( var n = 0; for _ in items then ( n += 1 ); n )
assert(sink(...list(Box(1), Box(2))) == 2)
```

## Reachability PathKey.widen and Origin.widen converge on delayed sibling-field loop shift

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (r: Root, n: int) -> (
    def a0 = r.a.x; var a1: Box? = null; var a2: Box? = null; var a3: Box? = null; var a4 = r.a.y
    var i = 0
    while i < n then (
        if i == 0 then ( def tmp = Box(0); discard(tmp) )
        a4 = a3; a3 = a2; a2 = a1; a1 = a0; i += 1
    )
    if a4 != null then ( a4.v = 1 )
)
```

```error
Cannot assign to field .v through const borrowed reference
```

## Reachability Origin.join flattens element taint across param and this branches

```babble
;; skip interpreter-lean: unsupported: 'list'
def Mix = class (var v: int) (
    def joinPT = fn shared (f: bool, b: shared Box, o: list of any): int -> (
        def l1 = if f then ( list of any (b) ) else ( o )
        def l2 = if f then ( list of any (this) ) else ( o )
        def l3 = if f then ( list of Box () ) else ( list(b) )
        l1.size() + l2.size() + l3.size()
    )
)
assert(Mix(1).joinPT(true, Box(2), list of any ()) == 2)
```

## Reachability Origin.join and Provenance.union combine param, this, and external taint

```babble
;; skip interpreter-lean: unsupported: 'list'
def gBox = Box(7)
def Mix = class (var v: int) (
    def joinExt = fn io mut shared (flag: bool, b: mut shared Box, other: list of mut any): int -> (
        def l = if flag then ( list of mut any (gBox) ) else ( other )
        def mix = list of mut any (); mix.add(b); mix.add(this); mix.add(gBox)
        l.size() + mix.size()
    )
)
assert(Mix(1).joinExt(true, Box(2), list of mut any ()) == 4)
```

## Reachability staticallySameObject detects branch-joined root alias against field path

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def mutBoxReadPair = fn (b: mut Box, p: Pair): int -> ( b.v += 1; p.a.v )
def bad = fn (flag: bool, p: mut Pair, p2: Pair): int -> (
    def alias = if flag then ( p ) else ( p2 )
    mutBoxReadPair(p.a, alias)
)
```

```error
Exclusivity error: mut target p.a aliases argument alias
```

## Reachability staticallySameObject detects reverse order and truncates deep field paths

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def mutPairReadBox = fn (p: mut Pair, b: Box): int -> ( p.a.v += 1; b.v )
def bad = fn (flag: bool, p: mut Pair, p2: mut Pair): int -> (
    def alias = if flag then ( p ) else ( p2 )
    mutPairReadBox(alias, p.a)
)
```

```error
Exclusivity error: mut target alias aliases argument p.a
```

## Reachability PathKey.append truncates five-level field chains cleanly

```babble
;; skip verifier-lean: outside the fragment: comparison with null
def Link = class (def next: Link?) ()
def read5 = fn (n: Link): bool -> (
    def a = n.next; if a == null then ( false ) else (
    def b = a.next; if b == null then ( false ) else (
    def c = b.next; if c == null then ( false ) else (
    def d = c.next; if d == null then ( false ) else ( d.next == null ))))
)
assert(read5(Link(null)) == false)
```
