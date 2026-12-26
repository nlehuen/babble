# Adversarial DRF and concurrency escape regressions

References: `BIP043`, `BIP032`, `BIP046-I4` (verified DRF invariants over `BIP053`'s 2x3 capability grid).

```skip
interpreter-lean: expects a front-end error
```

## Reject double move of unique collection across sibling branches

```babble
def xs = list(1, 2)
parallel (
    def a = move(xs)
    def b = move(xs)
) then (a.size() + b.size())
```

```diagnostic
error[E0201]: Cannot move 'xs' in parallel while another branch also uses it
  --> <input>:3:13
   |
 3 |     def a = move(xs)
   |             ^^^^^^^^

error[E0201]: Cannot move 'xs' in parallel while another branch also uses it
  --> <input>:4:13
   |
 4 |     def b = move(xs)
   |             ^^^^^^^^
```

## Reject move in one branch while sibling reads same binding

```babble
def xs = list(1, 2)
parallel (
    def a = move(xs)
    def b = xs.size()
) then (a.size() + b)
```

```diagnostic
error[E0201]: Cannot move 'xs' in parallel while another branch also uses it
  --> <input>:3:13
   |
 3 |     def a = move(xs)
   |             ^^^^^^^^
```

## Reject unmoved outer collection mutation in parallel branch

```babble
# skip babblebabble: expects a front-end error
def xs = list(1, 2)
parallel (
    def a = (xs.add(3); 1)
    def b = xs.size()
) then (a + b)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'xs' without move
  --> <input>:3:13
   |
 3 |     def a = (xs.add(3); 1)
   |             ^^^^^^^^^^^^^^
```

## Reject outer var read in parallel branch

```babble
# skip babblebabble: expects a front-end error
var n = 1
parallel (
    def a = n + 1
    def b = 2
) then (a + b)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: captures mutable variable 'n'
  --> <input>:3:13
   |
 3 |     def a = n + 1
   |             ^^^^^
```

## Reject outer var write in parallel branch

```babble
# skip babblebabble: expects a front-end error
var n = 1
parallel (
    def a = (n = 2; 1)
    def b = 3
) then (a + b)
```

```diagnostic
error[E0201]: Parallel branch must be threadsafe: writes outer variable 'n'
  --> <input>:3:13
   |
 3 |     def a = (n = 2; 1)
   |             ^^^^^^^^^^
```

## Reject mut shared collection capture across parallel branches

```babble
# skip babblebabble: expects a front-end error
def a = list(1, 2)
def b: mut shared list of int = a
parallel (
    def s1 = a.size()
    def s2 = b.size()
) then (s1 + s2)
```

```diagnostic
error[E0201]: Parallel branch must be threadsafe: captures non-Sync variable 'a'
  --> <input>:4:14
   |
 4 |     def s1 = a.size()
   |              ^^^^^^^^

error[E0201]: Parallel branch must be threadsafe: captures non-Sync variable 'b'
  --> <input>:5:14
   |
 5 |     def s2 = b.size()
   |              ^^^^^^^^
```

## Reject aliased elements in std/parallel.forEachMut

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def Cell = class (var n: int) (
    def inc = fn mut (): null -> (this.n += 1; null)
)
def c = Cell(0)
def xs = list of mut Cell (c, c)
par.forEachMut(move(xs), fn threadsafe (x: mut Cell): null -> (x.inc(); null))
```

```diagnostic
error[E0312]: Cannot move xs: variable is not unique (reaches a non-unique value)
  --> <input>:7:21
   |
 7 | par.forEachMut(move(xs), fn threadsafe (x: mut Cell): null -> (x.inc(); null))
   |                     ^^
```

## Reject non-associative combiner in std/parallel.reduce

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def r = fn (a: int, b: int): int -> (a - b)
def useReduce = fn (op: fn threadsafe associative (int, int): int): int -> (
    par.reduce(1..4, 0, op)
)
useReduce(r)
```

```diagnostic
error[E0309]: Type error: expected threadsafe associative (p0: int, p1: int): int, got threadsafe (a: int, b: int): int
  --> <input>:6:11
   |
 6 | useReduce(r)
   |           ^
```

## Reject non-threadsafe callback in std/parallel.map

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
var acc = 0
def bad = fn io (x: int): int -> (acc += x; acc)
def useMap = fn (f: fn threadsafe (int): int): mut unique list of int -> (
    par.map(0..<4, f)
)
useMap(bad)
```

```diagnostic
error[E0311]: Type error: expected threadsafe (p0: int): int, got io (x: int): int
  --> <input>:7:8
   |
 7 | useMap(bad)
   |        ^^^
```

## Reject non-threadsafe callback forwarded through calling HOF

```babble
# skip babblebabble: expects a front-end error
var acc = 0
def bad = fn io (x: int): int -> (acc += x; acc)
def apply = fn threadsafe calling f (f: fn threadsafe (int): int, x: int): int -> (f(x))
apply(bad, 1)
```

```diagnostic
error[E0311]: Type error: expected mut io threadsafe (p0: int): int, got io (x: int): int
  --> <input>:4:7
   |
 4 | apply(bad, 1)
   |       ^^^
```

## Reject returning non-Send interface value from parallel branch

```babble
# skip babblebabble: expects a front-end error
def Handle = interface (def id: fn (): int)
def Impl = record (n: int) implements Handle (def id = fn (): int -> (this.n))
parallel (
    def a: Handle = Impl(1)
    def b = 2
) then (b)
```

```diagnostic
error[E0230]: Parallel branch result 'a' is not Send: Handle
  --> <input>:4:21
   |
 4 |     def a: Handle = Impl(1)
   |                     ^^^^^^^
```

## Reject nested parallel moving outer binding while outer sibling reads it

```babble
# skip babblebabble: expects a front-end error
def xs = list(1, 2, 3)
parallel (
    def a = parallel (
        def inner = move(xs)
        def y = 1
    ) then (inner.add(4); inner.size() + y)
    def b = xs.size()
) then (a + b)
```

```diagnostic
error[E0201]: Cannot move 'xs' in parallel while another branch also uses it
  --> <input>:3:13
   |
 3 | |     def a = parallel (
 4 | |         def inner = move(xs)
 5 | |         def y = 1
 6 | |     ) then (inner.add(4); inner.size() + y)
   | |^
```

## Reject nested parallel reading outer binding while outer sibling moves it

```babble
# skip babblebabble: expects a front-end error
def xs = list(1, 2, 3)
parallel (
    def a = move(xs)
    def b = parallel (
        def n = xs.size()
        def m = 1
    ) then (n + m)
) then (a.size() + b)
```

```diagnostic
error[E0201]: Cannot move 'xs' in parallel while another branch also uses it
  --> <input>:3:13
   |
 3 |     def a = move(xs)
   |             ^^^^^^^^
```

## Reject scoped-borrow escape returning outer mutable list from parallel branch

```babble
def xs = list(1, 2, 3)
parallel (
    def a = xs
    def b = xs.size()
) then (a.size() + b)
```

```diagnostic
error[E0306]: Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)
  --> <input>:3:13
   |
 3 |     def a = xs
   |             ^^
```

## Reject indirect scoped-borrow escape via Box wrapper from parallel branch

```babble
# skip babblebabble: expects a front-end error
def Box = class (def items: mut list of int)
def xs = list(1, 2, 3)
parallel (
    def a = Box(xs)
    def b = xs.size()
) then (a.items.size() + b)
```

```diagnostic
error[E0306]: Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)
  --> <input>:4:13
   |
 4 |     def a = Box(xs)
   |             ^^^^^^^
```

## Reject scoped-borrow escape via mutable element extracted from outer list

```babble
# skip babblebabble: expects a front-end error
def Cell = class (var n: int)
def xs = list of mut Cell (Cell(1))
parallel (
    def a = xs.get(0)
    def b = xs.size()
) then (a.n + b)
```

```diagnostic
error[E0306]: Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)
  --> <input>:4:13
   |
 4 |     def a = xs.get(0)
   |             ^^^^^^^^^
```

## Reject transitive element aliasing in std/parallel.forEachMut

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def Cell = class (var n: int) (
    def inc = fn mut (): null -> (this.n += 1; null)
)
def Box = class (def inner: mut Cell) (
    def bump = fn mut (): null -> (this.inner.inc())
)
def c = Cell(0)
def b1 = Box(c)
def b2 = Box(c)
def xs = list of mut Box (b1, b2)
par.forEachMut(move(xs), fn threadsafe (b: mut Box): null -> (b.bump(); null))
```

```diagnostic
error[E0312]: Cannot move xs: variable is not unique (reaches a non-unique value)
  --> <input>:12:21
   |
12 | par.forEachMut(move(xs), fn threadsafe (b: mut Box): null -> (b.bump(); null))
   |                     ^^
```

## Reject mutating outer unique class field inside parallel without move

```babble
# skip babblebabble: expects a front-end error
def Box = class (var n: int)
def b = Box(0)
parallel (
    def a = (b.n = 1; 1)
    def c = b.n
) then (a + c)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'b' without move
  --> <input>:4:13
   |
 4 |     def a = (b.n = 1; 1)
   |             ^^^^^^^^^^^^
```

## Reject non-Send generic class, tuple, union, and nullable against Send bound

```babble
# skip babblebabble: expects a front-end error
def NonSend = interface (def get: fn (): int)
def Box of T = class (def v: T)
def acceptSend of (T: Send) = fn (x: T): int -> (1)
def Impl = record (n: int) implements NonSend (def get = fn (): int -> (this.n))
def b: Box of NonSend = Box of NonSend (Impl(1))
acceptSend(b)
```

```diagnostic
error[E0306]: Type error: type argument Box(borrowed NonSend) does not satisfy bound Send
  --> <input>:6:1
   |
 6 | acceptSend(b)
   | ^^^^^^^^^^^^^
```

## Reject non-Send union against Send bound

```babble
# skip babblebabble: expects a front-end error
def NonSend = interface (def get: fn (): int)
def Impl = record (n: int) implements NonSend (def get = fn (): int -> (this.n))
def acceptSend of (T: Send) = fn (x: T): int -> (1)
def u: int | NonSend = Impl(2)
acceptSend(u)
```

```diagnostic
error[E0205]: Type error: type argument int | NonSend does not satisfy bound Send
  --> <input>:5:1
   |
 5 | acceptSend(u)
   | ^^^^^^^^^^^^^
```

## Reject return out of parallel branch

```babble
# skip babblebabble: expects a front-end error
def f = fn (): int -> (
    parallel (
        def a = (return 1)
        def b = 2
    ) then (a + b)
)
f()
```

```diagnostic
error[E0201]: Cannot return out of a parallel branch
  --> <input>:3:18
   |
 3 |         def a = (return 1)
   |                  ^^^^^^^^
```

## Reject writing outer var directly inside parallel branch

```babble
# skip babblebabble: expects a front-end error
var x = 1
parallel (
    def a = (x = 5; 1)
    def b = 2
) then (a + b)
```

```diagnostic
error[E0201]: Parallel branch must be threadsafe: writes outer variable 'x'
  --> <input>:3:13
   |
 3 |     def a = (x = 5; 1)
   |             ^^^^^^^^^^
```

## Reject mutating outer list through local alias inside parallel branch

```babble
# skip babblebabble: expects a front-end error
def xs = list(1, 2)
parallel (
    def a = (def al = xs; al.add(3); 1)
    def b = xs.size()
) then (a + b)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'xs' without move
  --> <input>:3:13
   |
 3 |     def a = (def al = xs; al.add(3); 1)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reject moving outer binding while sibling branch mutates it

```babble
# skip babblebabble: expects a front-end error
def xs = list(1, 2)
parallel (
    def a = move(xs)
    def b = (xs.add(3); 1)
) then (a.size() + b)
```

```diagnostic
error[E0201]: Cannot move 'xs' in parallel while another branch also uses it
  --> <input>:3:13
   |
 3 |     def a = move(xs)
   |             ^^^^^^^^

error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'xs' without move
  --> <input>:4:13
   |
 4 |     def b = (xs.add(3); 1)
   |             ^^^^^^^^^^^^^^
```

## Reject moving deeply-unique non-Send interface value into parallel branch

```babble
# skip babblebabble: expects a front-end error
def Handle = interface (def id: fn (): int)
def Impl = class (var n: int) implements Handle (def id = fn (): int -> (this.n))
def h: mut unique Handle = Impl(1)
parallel (
    def a = (def x = move(h); 1)
    def b = 2
) then (a + b)
```

```diagnostic
error[E0201]: Cannot move non-Send variable 'h' into parallel branch
  --> <input>:5:13
   |
 5 |     def a = (def x = move(h); 1)
   |             ^^^^^^^^^^^^^^^^^^^^

error[E0201]: Parallel branch must be threadsafe: captures non-Sync variable 'h'
  --> <input>:5:13
   |
 5 |     def a = (def x = move(h); 1)
   |             ^^^^^^^^^^^^^^^^^^^^
```

## Sibling parallel branches cannot concurrently mutate this (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def C = class (var n: int) (
    def race = fn mut (): int -> (
        parallel (
            def a = (this.n += 1; 1)
            def b = (this.n += 1; 2)
        ) then (a + b)
    )
)
C(0).race()
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: mutates 'this' inside parallel branch
  --> <input>:4:21
   |
 4 |             def a = (this.n += 1; 1)
   |                     ^^^^^^^^^^^^^^^^

error[E0303]: Parallel branch must be threadsafe: mutates 'this' inside parallel branch
  --> <input>:5:21
   |
 5 |             def b = (this.n += 1; 2)
   |                     ^^^^^^^^^^^^^^^^
```

## Parallel branch binding cannot forge mut shared from const shared (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def xs: const shared list of int = freeze(list(1, 2))
parallel (
    def m: mut shared list of int = xs
    def k = 0
) then (
    m.add(99)
    xs.size()
)
```

```diagnostic
error[E0312]: Cannot transfer const shared to mut shared (parallel binding m)
  --> <input>:3:37
   |
 3 |     def m: mut shared list of int = xs
   |                                     ^^
```
