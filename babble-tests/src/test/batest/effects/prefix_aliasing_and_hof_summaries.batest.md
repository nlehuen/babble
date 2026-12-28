# Prefix-overlap mut exclusivity, widened loop alias chains, nested WTO recursion,

and single-pass symbolic HOF summaries (including cross-module readParams forwarding).
References: BIP027-I4, BIP027-D5, BIP019 §4, Reachability, SymbolicEffectSummary, EffectFixpointDriver

```babble
# babble module=hof_lib.ba
# Virtual module exporting parametric HOFs (direct and nested) to verify single-pass
# SymbolicEffectSummary parity across module boundaries.

export def Box = class (var v: int)
export def applyBox = fn (f: fn (Box): int, b: Box): int -> ( f(b) )
export def applyBox2 = fn (f: fn (Box): int, b: Box): int -> ( applyBox(f, b) )
export def applyMutBox = fn (f: fn (mut Box): int, b: mut Box): int -> ( f(b) )
```

```babble
# babble preamble
def Box = class (var v: int)
def Pair = class (def a: mut Box, def b: mut Box)
def Node = class (var v: int, def next: mut Node?)

def swapBoxes = fn (x: mut Box, y: mut Box) -> (
    def t = x.v
    x.v = y.v
    y.v = t
)

def mutatePairAndReadBox = fn (p: mut Pair, b: Box): int -> (
    p.a.v = p.a.v + 1
    b.v
)

def mutateBoxAndReadPair = fn (b: mut Box, p: Pair): int -> (
    b.v = b.v + 1
    p.a.v
)
```

## Disjoint sibling fields of the same root remain allowed under BIP027-D5

```babble
def p = Pair(Box(1), Box(2))
swapBoxes(p.a, p.b)
assert(p.a.v == 2 and p.b.v == 1)
```

## Prefix overlap: mut whole pair aliases its field pair.a (BIP027-D5)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p = Pair(Box(1), Box(2))
mutatePairAndReadBox(p, p.a)
```

```diagnostic
error[E0306]: Exclusivity error: mut target p aliases argument p.a
  --> <input>:21:25
   |
21 | mutatePairAndReadBox(p, p.a)
   |                         ^^^
```

## Reverse prefix overlap: mut field pair.a aliases whole pair (BIP027-D5)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p = Pair(Box(1), Box(2))
mutateBoxAndReadPair(p.a, p)
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument p
  --> <input>:21:27
   |
21 | mutateBoxAndReadPair(p.a, p)
   |                           ^
```

## Alias-root prefix overlap: local alias of pair overlaps pair.a

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p = Pair(Box(1), Box(2))
def alias = p
mutatePairAndReadBox(alias, p.a)
```

```diagnostic
error[E0306]: Exclusivity error: mut target alias aliases argument p.a
  --> <input>:22:29
   |
22 | mutatePairAndReadBox(alias, p.a)
   |                             ^^^
```

## Depth-bounded access paths (k = 3): prefix overlap still caught past depth 3

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def touch = fn (x: mut Node?, y: Node?) -> ( if x != null then ( x.v = 9 ) )
def n = Node(1, Node(2, Node(3, Node(4, Node(5, null)))))
def a = n.next
def b = if a != null then ( a.next ) else ( null )
def c = if b != null then ( b.next ) else ( null )
def d = if c != null then ( c.next ) else ( null )
touch(n, d)
```

```diagnostic
error[E0306]: Exclusivity error: mut target n aliases argument d
  --> <input>:26:10
   |
26 | touch(n, d)
   |          ^
```

## Deep loop alias chain (> 8 iterations): widened loop fixpoint detects param mutation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (p: Box, q: mut Box): int -> (
    def a0 = p; var a1 = q; var a2 = q; var a3 = q; var a4 = q
    var a5 = q; var a6 = q; var a7 = q; var a8 = q; var a9 = q
    var i = 0
    while i < 12 do (
        a9 = a8; a8 = a7; a7 = a6; a6 = a5; a5 = a4
        a4 = a3; a3 = a2; a2 = a1; a1 = a0; i = i + 1
    )
    a9.v = 1
    p.v
)
f(Box(0), Box(0))
```

```diagnostic
error[E0303]: Cannot mutate parameter p (field assignment .v): mark parameter as mut p
  --> <input>:28:5
   |
28 |     a9.v = 1
   |     ^^^^^^^^

error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:28:5
   |
28 |     a9.v = 1
   |     ^^^^^^^^
```

## Widened loop traversing linked path chain converges and catches param mutation

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def walkAndMut = fn (head: Node): int -> (
    var cur: Node? = head
    while cur != null do (
        cur.v = cur.v + 1
        cur = cur.next
    )
    head.v
)
walkAndMut(Node(1, null))
```

```diagnostic
error[E0303]: Cannot mutate parameter head (field assignment .v): mark parameter as mut head
  --> <input>:23:9
   |
23 |         cur.v = cur.v + 1
   |         ^^^^^^^^^^^^^^^^^

error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:23:9
   |
23 |         cur.v = cur.v + 1
   |         ^^^^^^^^^^^^^^^^^
```

## Cross-module single-pass HOF: pure callback and transitive nested HOF in pure context

```babble
# skip interpreter-lean: virtual modules
def hof = import("hof_lib.ba")
def readBox = fn (b: hof.Box): int -> ( b.v )
def runPure = fn (b: shared hof.Box): int -> (
    hof.applyBox(readBox, b) + hof.applyBox2(readBox, b)
)
assert(runPure(freeze(hof.Box(21))) == 42)
```

## Cross-module BIP019 readParams forwarding: reading an external mutable Box via HOF is volatile

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: virtual modules
def hof = import("hof_lib.ba")
def globalBox = hof.Box(7)
def readBox = fn (b: hof.Box): int -> ( b.v )
def bad = fn (): int -> ( hof.applyBox2(readBox, globalBox) )
bad()
```

```diagnostic
error[E0302]: Function bad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:23:11
   |
23 | def bad = fn (): int -> ( hof.applyBox2(readBox, globalBox) )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Cross-module HOF mut forwarding: passing mut callback rejects non-mut caller param

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: virtual modules
def hof = import("hof_lib.ba")
def bump = fn (b: mut hof.Box): int -> ( b.v = b.v + 1; b.v )
def bad = fn (b: hof.Box): int -> ( hof.applyMutBox(bump, b) )
bad(hof.Box(1))
```

```diagnostic
error[E0303]: Cannot mutate parameter b (mut parameter b): mark parameter as mut b
  --> <input>:22:59
   |
22 | def bad = fn (b: hof.Box): int -> ( hof.applyMutBox(bump, b) )
   |                                                           ^

error[E0306]: Cannot pass const borrowed value to mut borrowed parameter
  --> <input>:22:59
   |
22 | def bad = fn (b: hof.Box): int -> ( hof.applyMutBox(bump, b) )
   |                                                           ^
```

## Intra-file transitive HOF forwarding with frame-local closure

```babble
def apply1 = fn (f: fn (int): int, x: int): int -> ( f(x) )
def apply2 = fn (f: fn (int): int, x: int): int -> ( apply1(f, x) )
def compute = fn (n: int): int -> (
    var acc = 0
    def addTo = fn (k: int): int -> ( acc = acc + k; acc )
    apply2(addTo, n) + apply2(addTo, n)
)
assert(compute(10) == 30)
```

## Nested mutually recursive WTO cycle (f -> g <-> h, g -> f) propagates IO to outer head

```babble
# skip interpreter-lean: expects a front-end error
def h = fn io (n: int): int -> ( if n > 0 then ( println(n); g(n - 1) ) else ( 0 ) )
def g = fn io (n: int): int -> ( if n > 1 then ( h(n - 1) ) else ( f(n - 1) ) )
def f = fn (n: int): int -> ( if n > 0 then ( g(n - 1) ) else ( 0 ) )
f(0)
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:22:9
   |
22 | def f = fn (n: int): int -> ( if n > 0 then ( g(n - 1) ) else ( 0 ) )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
