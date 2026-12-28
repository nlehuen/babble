# For loops, multi-tier iterables/iterators, parameterized static factories, break/continue, narrowing, and l...

References: BIP013 (iterators and for loops), BIP016 (effect checks)
Shared custom iterable fixture for loop-variable type narrowing cases

```babble
# babble preamble
def Item = interface ( def k: fn (): int )
def Sub = class (def r: double) implements Item ( def k = fn (): int -> ( 1 ) )
def Other = class () implements Item ( def k = fn (): int -> ( 2 ) )
def ItemIter = class (private var i: int) (
    def hasNext = fn (): bool -> ( this.i < 2 )
    def next = fn mut (): Item -> ( this.i += 1; if this.i == 1 then ( Other() ) else ( Sub(2.5) ) )
)
def Items = class () ( def iterator = fn (): ItemIter -> ( ItemIter(0) ) )
```

## Case 1

```babble
# skip interpreter-lean: unsupported: 'list'
def foo = (list of int).of(1, 2, 3)
var sum = 0
for value in foo do (
    sum += value
)
assert(sum == 6)
```

## Case 2

```babble
# skip interpreter-lean: unsupported: 'list'
def a = list.of(10, 20, 30)
def b = (list of int).of()
var s = 0
for x in a do ( s += x )
def r = for x in b do ( x )
assert(s == 60)
assert(r == null)
```

## Case 3

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def xs = (java.util.List of int).of(2, 4, 6)
var total = 0
for v in xs do ( total += v )
assert(total == 12)
```

## Case 4

```babble
# skip interpreter-lean: unsupported: 'set'
def s = (set of string).of("hi", "there")
var len = 0
for w in s do ( len += w.length() )
def m = (map of (string, int)).of("a", 3, "b", 4)
var msum = 0
for e in m.entrySet() do ( msum += e.getValue() )
assert(len == 7)
assert(msum == 7)
```

## `setValue` on an iterated entry writes through to the map

```babble
# skip interpreter-lean: unsupported: 'map'
def m = map(entry("a", 1), entry("b", 2))
for e in m.entrySet() do (
    def old = e.setValue(e.getValue() * 10)
    assert(e.getValue() == old * 10)
)
assert(m.get("a") == 10 and m.get("b") == 20)
```

## Case 5

```babble
# skip interpreter-lean: unsupported: char literal
def cs = "abcd".toCharArray()
var n = 0
for c in cs do (
    if c == 'b' then ( continue )
    n += 1
)
def parts = "x,y,z".split(",")
var out = ""
for p in parts do (
    if p == "z" then ( break )
    out = out + p
)
assert(n == 3)
assert(out == "xy")
```

## Case 6

```babble
# skip interpreter-lean: unsupported: 'list'
def it = list(1, 2, 3, 4).iterator()
var acc = 0
for v in it do ( acc += v )
assert(acc == 10)
```

## Duck-typed custom iterable with unboxed int next()

```babble
# skip interpreter-lean: unsupported: for over object
def CounterIter = class (n: int) (
    var i: int = 0
    def hasNext = fn (): bool -> ( this.i < n )
    def next = fn mut (): int -> (
        def cur = this.i
        this.i += 1
        cur
    )
)
def Counter = record (n: int) (
    def iterator = fn (): CounterIter -> ( CounterIter(this.n) )
)
var s = 0
for v in Counter(5) do ( s += v )
assert(s == 10)
```

## Duck-typed custom iterator used directly without iterator()

```babble
# skip interpreter-lean: unsupported: for over object
def Countdown = class (n: int) (
    var cur: int = n
    def hasNext = fn (): bool -> ( this.cur > 0 )
    def next = fn mut (): int -> (
        def v = this.cur
        this.cur -= 1
        v
    )
)
var acc = 0
for v in Countdown(4) do ( acc = acc * 10 + v )
assert(acc == 4321)
```

## Per-iteration binding is fresh for closures

```babble
# skip interpreter-lean: unsupported: 'list'
def fns = list of (fn (): int) ()
for v in (list of int).of(10, 20, 30) do (
    fns.add(fn (): int -> ( v ))
)
assert(fns.get(0)() == 10)
assert(fns.get(1)() == 20)
assert(fns.get(2)() == 30)
```

## Loop variable may shadow outer iterable name

```babble
# skip interpreter-lean: unsupported: 'list'
def x = (list of int).of(1, 2, 3)
var sum = 0
for x in x do ( sum += x )
assert(sum == 6)
assert(x.size() == 3)
```

## Case 11

```babble
# skip interpreter-lean: unsupported: 'list'
var sum = 0.0
for x: double in (list of int).of(1, 2, 3) do ( sum += x )
assert(sum == 6.0)
```

## Case 12

```babble
# skip interpreter-lean: unsupported: 'list'
def r1 = for v in (list of int).of(1, 2, 3) do ( v * 2 )
def r2 = for v in (list of int).of(1, 2, 3) do (
    if v == 2 then ( break )
    v * 2
)
def r3 = for v in (list of int).of(1, 2, 3) do (
    if v == 2 then ( break 99 )
    v * 2
)
assert(r1 == 6)
assert(r2 == null)
assert(r3 == 99)
```

## Case 13

```babble
var i = 0
var sum = 0
while i < 6 do (
    i += 1
    if i == 3 then ( continue )
    if i == 5 then ( break )
    sum += i
)
def w = while true do (
    if true then ( break 2.5 )
    1
)
assert(sum == 7)
assert(w == 2.5)
```

## Case 14

```babble
# skip interpreter-lean: unsupported: 'list'
var total = 0
for i in (list of int).of(1, 2, 3) do (
    for j in (list of int).of(10, 20, 30) do (
        if j == 20 then ( continue )
        if j == 30 then ( break )
        total += i * j
    )
)
assert(total == 60)
```

## Case 15

```babble
# skip interpreter-lean: unsupported: 'list'
def sumFrozen = fn (xs: shared list of int): int -> (
    var s = 0
    for v in xs do ( s += v )
    s
)
def f = freeze(list(3, 4, 5))
assert(sumFrozen(f) == 12)
```

## memberName compatibility: `in` remains valid after `.`

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: same
# skip wasm: not portable: java.lang.System.in
assert(not same(java.lang.System.in, null))
```

## Error: Type error: cannot iterate over nullable type list(int)?

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def xs: list? of int = null
for v in xs do ( println(v) )
```

```diagnostic
error[E0212]: Type error: cannot iterate over nullable type list(int)?
  --> <input>:10:10
   |
10 | for v in xs do ( println(v) )
   |          ^^
```

## string is not directly iterable (BIP013-D4)

```babble
# skip interpreter-lean: expects a front-end error
for c in "hello" do ( println(c) )
```

```diagnostic
error[E0201]: Not iterable: string
  --> <input>:9:10
   |
 9 | for c in "hello" do ( println(c) )
   |          ^^^^^^^
```

## map is not directly iterable (BIP013-D5)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def m = (map of (string, int)).of("a", 1)
for e in m do ( println(e) )
```

```diagnostic
error[E0201]: Not iterable: map(string, int)
  --> <input>:10:10
   |
10 | for e in m do ( println(e) )
   |          ^
```

## Error: Cannot assign to loop variable: v

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
for v in (list of int).of(1, 2) do (
    v = 3
)
```

```diagnostic
error[E0201]: Cannot assign to loop variable: v
  --> <input>:10:5
   |
10 |     v = 3
   |     ^
```

## Error: Name already defined: v

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
for v in (list of int).of(1, 2) do (
    def v = 3
)
```

```diagnostic
error[E0102]: Name already defined: v
  --> <input>:10:9
   |
 9 | | for v in (list of int).of(1, 2) do (
10 | |     def v = 3
11 | | )
   | |- previous definition of 'v' here
10 |     def v = 3
   |         ^
```

## Error: break outside of a loop

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
break
```

```diagnostic
error[E0104]: break outside of a loop
  --> <input>:9:1
   |
 9 | break
   | ^^^^^
```

## Error: continue outside of a loop

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
continue
```

```diagnostic
error[E0104]: continue outside of a loop
  --> <input>:9:1
   |
 9 | continue
   | ^^^^^^^^
```

## break cannot cross a function boundary inside a loop

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
for v in (list of int).of(1, 2) do (
    def f = fn () -> ( break )
    f()
)
```

```diagnostic
error[E0104]: break outside of a loop
  --> <input>:10:24
   |
10 |     def f = fn () -> ( break )
   |                        ^^^^^
```

## Mutating a collection while iterating over it in a pure/hermetic function (BIP013-D8)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (xs: mut list of int) -> (
    for v in xs do (
        xs.add(v)
    )
)
```

```diagnostic
error[E0303]: Cannot mutate collection while iterating over it
  --> <input>:11:9
   |
11 |         xs.add(v)
   |         ^^^^^^^^^
```

## is narrows a for-loop variable (fresh read-only binding per iteration), also across and

```babble
# skip interpreter-lean: unsupported: 'list'
def rs = list of double ()
def ks = list of int ()
for h in Items() do (
    if h is Sub and h.r > 1.0 then ( rs.add(h.r) )
    if not (h is Sub) then ( ks.add(h.k()) )
)
assert(rs == list.of(2.5))
assert(ks == list.of(2))
```

## Narrowing of a for-loop variable ends with its if

```babble
# skip interpreter-lean: expects a front-end error
for h in Items() do (
    if h is Sub then ( assert(h.k() == 1) )
    discard(h.r)
)
```

```diagnostic
error[E0210]: No such member: r
  --> <input>:11:13
   |
11 |     discard(h.r)
   |             ^^^
```

## Babble custom iterable returning a Java Iterator (BABBLE_TO_JAVA_ITERABLE): normal, continue, and break

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
def Bag = class (def xs: list of int) (
    def iterator = fn (): java.util.Iterator of int -> ( this.xs.iterator() )
)
var all = 0
for v in Bag(list(1, 2, 3)) do ( all += v )
def stopped = for v in Bag(list(1, 2, 3, 4)) do (
    if v == 2 then ( continue )
    if v == 3 then ( break v * 10 )
    v
)
assert(all == 6 and stopped == 30)
```

## Custom Babble iterable supports continue and break with a value

```babble
# skip interpreter-lean: unsupported: for over object
var skipped = 0
for h in Items() do (
    if h.k() == 2 then ( continue )
    skipped += h.k()
)
def hit = for h in Items() do (
    if h.k() == 2 then ( break 77 )
    0
)
assert(skipped == 1 and hit == 77)
```

## Iterable intersection (`Iterable & Serializable`)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.util.ArrayList
def sumInter = fn (xs: java.lang.Iterable of int & java.io.Serializable): int -> (
    var s = 0; for v in xs do ( s += v ); s
)
assert(sumInter(java.util.ArrayList of int (list(2, 3))) == 5)
```

## Frozen bounded-TypeVar iterable

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.util.ArrayList
def sumBound of (T: java.lang.Iterable of int) = fn (xs: shared T): int -> (
    var s = 0; for v in xs do ( s += v ); s
)
assert(sumBound(freeze(java.util.ArrayList of int (list(4, 5)))) == 9)
```

## Union with a non-iterable branch is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (x: list of int | int) -> ( for v in x do ( discard(v) ) )
```

```diagnostic
error[E0201]: Not iterable: list(int) | int
  --> <input>:9:51
   |
 9 | def bad = fn (x: list of int | int) -> ( for v in x do ( discard(v) ) )
   |                                                   ^
```

## Babble class with wrong hasNext return type is not iterable

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def BadIt = class () (
    def hasNext = fn (): int -> ( 0 )
    def next = fn (): int -> ( 0 )
)
for v in BadIt() do ( discard(v) )
```

```diagnostic
error[E0201]: Not iterable: BadIt
  --> <input>:13:10
   |
13 | for v in BadIt() do ( discard(v) )
   |          ^^^^^^^
```

## Babble class whose iterator() takes a required parameter is not iterable

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def BadCol = class () ( def iterator = fn (k: int): int -> ( k ) )
for v in BadCol() do ( discard(v) )
```

```diagnostic
error[E0201]: Not iterable: BadCol
  --> <input>:10:10
   |
10 | for v in BadCol() do ( discard(v) )
   |          ^^^^^^^^
```

## Babble class iterated as a Java Iterable

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def It = class (def n: int) implements java.lang.Iterable of int (
    def iterator = fn (): mut java.util.Iterator of int -> ( list(1, 2, this.n).iterator() )
)
for i in It(5) do ( println(i) )
```

```stdout
1
2
5
```

## Babble class iterated as a Java Iterator

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def Countdown = class (def n: int) implements java.util.Iterator of int (
    var left = this.n
    def hasNext = fn (): bool -> ( this.left > 0 )
    def next = fn mut (): int -> ( this.left -= 1; this.left + 1 )
)
for i in Countdown(3) do ( println(i) )
```

```stdout
3
2
1
```

## Babble iterable whose iterator is a Babble Java Iterator

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def Down = class (def n: int) implements java.util.Iterator of int (
    var k = this.n
    def hasNext = fn (): bool -> ( this.k > 0 )
    def next = fn mut (): int -> ( this.k -= 1; this.k + 1 )
)
def Box = class (def n: int) implements java.lang.Iterable of int (
    def iterator = fn (): mut unique java.util.Iterator of int -> ( Down(this.n) )
)
for i in Box(2) do ( println(i) )
```

```stdout
2
1
```

## Java iterator typed loop over a Babble iterator

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def Down = class (def n: int) implements java.util.Iterator of int (
    var k = this.n
    def hasNext = fn (): bool -> ( this.k > 0 )
    def next = fn mut (): int -> ( this.k -= 1; this.k + 1 )
)
def it: mut java.util.Iterator of int = Down(2)
for i in it do ( println(i) )
def able: java.lang.Iterable of int = list(7)
for i in able do ( println(i) )
```

```stdout
2
1
7
```

## Loop over a union of a Java iterable class and a list

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def Box = class (def n: int) implements java.lang.Iterable of int (
    def iterator = fn (): mut java.util.Iterator of int -> ( list(this.n).iterator() )
)
def f = fn (xs: mut shared Box | list of int): int -> ( var s = 0; for i in xs do ( s += i ); s )
println(f(Box(3)) + f(list(1, 2)))
```

```stdout
6
```

## Loop over a union of a Babble iterable and a list

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
def Bag = class (def n: int) (
    def iterator = fn shared (): java.util.Iterator of int -> ( list(this.n, this.n).iterator() )
)
def f = fn (xs: mut shared Bag | list of int): int -> ( var s = 0; for i in xs do ( s += i ); s )
println(f(Bag(3)) + f(list(1, 2)))
```

```stdout
9
```

## Loop over a union of a Babble iterable and a Babble iterator

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
def Bag = class (def n: int) (
    def iterator = fn shared (): java.util.Iterator of int -> ( list(this.n).iterator() )
)
def Tick = class (var k: int) (
    def hasNext = fn (): bool -> ( this.k > 0 )
    def next = fn mut (): int -> ( this.k -= 1; this.k + 1 )
)
def f = fn (xs: mut shared Bag | Tick): int -> ( var s = 0; for i in xs do ( s += i ); s )
println(f(Bag(5)) + f(Tick(3)))
```

```stdout
11
```

## An object with both iterator() and next() is iterated through iterator()

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
def Both = class (var k: int) (
    def hasNext = fn (): bool -> ( this.k > 0 )
    def next = fn mut (): int -> ( this.k -= 1; 100 )
    def iterator = fn shared (): java.util.Iterator of int -> ( list(1, 2).iterator() )
)
def f = fn (xs: mut shared Both | list of int): int -> ( var s = 0; for i in xs do ( s += i ); s )
println(f(Both(5)) + f(list(4)))
```

```stdout
7
```

## A list or a Babble iterator in one union

```babble
# skip interpreter-lean: unsupported: 'list'
def Tick = class (var k: int) (
    def hasNext = fn (): bool -> ( this.k > 0 )
    def next = fn mut (): int -> ( this.k -= 1; this.k + 1 )
)
def f = fn (xs: mut shared list of int | Tick): int -> ( var s = 0; for i in xs do ( s += i ); s )
println(f(list(10, 20)) + f(Tick(3)))
```

```stdout
36
```

## A statement loop's break value still unwinds every finally (BIP071-D1)

The loop's value is never used, so `break i * 100` only evaluates its operand, but it still runs
both `finally` blocks, inner first, before leaving the loop.

```babble
var log = 0
var i = 0
while i < 5 do (
    i += 1
    try (
        try (
            if i == 3 then (break i * 100)
        ) finally (
            log = log * 10 + 1
        )
    ) finally (
        log = log * 10 + 2
    )
)
assert(i == 3 and log == 121212)
```
