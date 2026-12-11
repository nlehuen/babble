# Adversarial DRF and concurrency escape regressions

References: `BIP043`, `BIP032`, `BIP046-I4` (verified DRF invariants over `BIP053`'s 2x3 capability grid).

```skip
babblebabble, interpreter-lean: expects a front-end error
```

## Reject double move of unique collection across sibling branches

```babble
def xs = list(1, 2)
parallel (
    def a = move(xs)
    def b = move(xs)
) then (a.size() + b.size())
```

```error
Cannot move 'xs' in parallel while another branch also uses it
```

## Reject move in one branch while sibling reads same binding

```babble
def xs = list(1, 2)
parallel (
    def a = move(xs)
    def b = xs.size()
) then (a.size() + b)
```

```error
Cannot move 'xs' in parallel while another branch also uses it
```

## Reject unmoved outer collection mutation in parallel branch

```babble
def xs = list(1, 2)
parallel (
    def a = (xs.add(3); 1)
    def b = xs.size()
) then (a + b)
```

```error
Parallel branch must be threadsafe: mutates outer variable 'xs' without move
```

## Reject outer var read in parallel branch

```babble
var n = 1
parallel (
    def a = n + 1
    def b = 2
) then (a + b)
```

```error
Parallel branch must be threadsafe: captures mutable variable 'n'
```

## Reject outer var write in parallel branch

```babble
var n = 1
parallel (
    def a = (n = 2; 1)
    def b = 3
) then (a + b)
```

```error
Parallel branch must be threadsafe: writes outer variable 'n'
```

## Reject mut shared collection capture across parallel branches

```babble
def a = list(1, 2)
def b: mut shared list of int = a
parallel (
    def s1 = a.size()
    def s2 = b.size()
) then (s1 + s2)
```

```error
Parallel branch must be threadsafe: captures non-Sync variable 'a'
```

## Reject aliased elements in std/parallel.forEachMut

```babble
def par = import("std/parallel")
def Cell = class (var n: int) (
    def inc = fn mut (): null -> (this.n += 1; null)
)
def c = Cell(0)
def xs = list of mut Cell (c, c)
par.forEachMut(move(xs), fn threadsafe (x: mut Cell): null -> (x.inc(); null))
```

```error
Cannot move xs: variable is not unique (reaches a non-unique value)
```

## Reject non-associative combiner in std/parallel.reduce

```babble
def par = import("std/parallel")
def r = fn (a: int, b: int): int -> (a - b)
def useReduce = fn (op: fn threadsafe associative (int, int): int): int -> (
    par.reduce(1..4, 0, op)
)
useReduce(r)
```

```error
Type error: expected threadsafe associative (p0: int, p1: int): int, got threadsafe (a: int, b: int): int
```

## Reject non-threadsafe callback in std/parallel.map

```babble
def par = import("std/parallel")
var acc = 0
def bad = fn io (x: int): int -> (acc += x; acc)
def useMap = fn (f: fn threadsafe (int): int): mut unique list of int -> (
    par.map(0..<4, f)
)
useMap(bad)
```

```error
Type error: expected threadsafe (p0: int): int, got io (x: int): int
```

## Reject non-threadsafe callback forwarded through calling HOF

```babble
var acc = 0
def bad = fn io (x: int): int -> (acc += x; acc)
def apply = fn threadsafe calling f (f: fn threadsafe (int): int, x: int): int -> (f(x))
apply(bad, 1)
```

```error
Type error: expected io threadsafe mut (p0: int): int, got io (x: int): int
```

## Reject returning non-Send interface value from parallel branch

```babble
def Handle = interface (def id: fn (): int)
def Impl = record (n: int) implements Handle (def id = fn (): int -> (this.n))
parallel (
    def a: Handle = Impl(1)
    def b = 2
) then (b)
```

```error
Parallel branch result 'a' is not Send: Handle
```

## Reject nested parallel moving outer binding while outer sibling reads it

```babble
def xs = list(1, 2, 3)
parallel (
    def a = parallel (
        def inner = move(xs)
        def y = 1
    ) then (inner.add(4); inner.size() + y)
    def b = xs.size()
) then (a + b)
```

```error
Cannot move 'xs' in parallel while another branch also uses it
```

## Reject nested parallel reading outer binding while outer sibling moves it

```babble
def xs = list(1, 2, 3)
parallel (
    def a = move(xs)
    def b = parallel (
        def n = xs.size()
        def m = 1
    ) then (n + m)
) then (a.size() + b)
```

```error
Cannot move 'xs' in parallel while another branch also uses it
```

## Reject scoped-borrow escape returning outer mutable list from parallel branch

```babble
def xs = list(1, 2, 3)
parallel (
    def a = xs
    def b = xs.size()
) then (a.size() + b)
```

```error
Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)
```

## Reject indirect scoped-borrow escape via Box wrapper from parallel branch

```babble
def Box = class (def items: mut list of int) ()
def xs = list(1, 2, 3)
parallel (
    def a = Box(xs)
    def b = xs.size()
) then (a.items.size() + b)
```

```error
Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)
```

## Reject scoped-borrow escape via mutable element extracted from outer list

```babble
def Cell = class (var n: int) ()
def xs = list of mut Cell (Cell(1))
parallel (
    def a = xs.get(0)
    def b = xs.size()
) then (a.n + b)
```

```error
Cannot return scoped-borrowed outer variable 'xs' from parallel branch: use move(xs) or freeze(...)
```

## Reject transitive element aliasing in std/parallel.forEachMut

```babble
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

```error
Cannot move xs: variable is not unique (reaches a non-unique value)
```

## Reject mutating outer unique class field inside parallel without move

```babble
def Box = class (var n: int) ()
def b = Box(0)
parallel (
    def a = (b.n = 1; 1)
    def c = b.n
) then (a + c)
```

```error
Parallel branch must be threadsafe: mutates outer variable 'b' without move
```

## Reject non-Send generic class, tuple, union, and nullable against Send bound

```babble
def NonSend = interface (def get: fn (): int)
def Box of T = class (def v: T) ()
def acceptSend = fn of (T: Send) (x: T): int -> (1)
def Impl = record (n: int) implements NonSend (def get = fn (): int -> (this.n))
def b: Box of NonSend = Box of NonSend (Impl(1))
acceptSend(b)
```

```error
Type error: type argument Box(borrowed NonSend) does not satisfy bound Send
```

## Reject non-Send union against Send bound

```babble
def NonSend = interface (def get: fn (): int)
def Impl = record (n: int) implements NonSend (def get = fn (): int -> (this.n))
def acceptSend = fn of (T: Send) (x: T): int -> (1)
def u: int | NonSend = Impl(2)
acceptSend(u)
```

```error
Type error: type argument int | NonSend does not satisfy bound Send
```

## Reject return out of parallel branch

```babble
def f = fn (): int -> (
    parallel (
        def a = (return 1)
        def b = 2
    ) then (a + b)
)
f()
```

```error
Cannot return out of a parallel branch
```

## Reject writing outer var directly inside parallel branch

```babble
var x = 1
parallel (
    def a = (x = 5; 1)
    def b = 2
) then (a + b)
```

```error
Parallel branch must be threadsafe: writes outer variable 'x'
```

## Reject mutating outer list through local alias inside parallel branch

```babble
def xs = list(1, 2)
parallel (
    def a = (def al = xs; al.add(3); 1)
    def b = xs.size()
) then (a + b)
```

```error
Parallel branch must be threadsafe: mutates outer variable 'xs' without move
```

## Reject moving outer binding while sibling branch mutates it

```babble
def xs = list(1, 2)
parallel (
    def a = move(xs)
    def b = (xs.add(3); 1)
) then (a.size() + b)
```

```error
Cannot move 'xs' in parallel while another branch also uses it
```

## Reject moving deeply-unique non-Send interface value into parallel branch

```babble
def Handle = interface (def id: fn (): int)
def Impl = class (var n: int) implements Handle (def id = fn (): int -> (this.n))
def h: mut unique Handle = Impl(1)
parallel (
    def a = (def x = move(h); 1)
    def b = 2
) then (a + b)
```

```error
Cannot move non-Send variable 'h' into parallel branch
```

## Sibling parallel branches cannot concurrently mutate this (BIP032 round 27)

```babble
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

```error
Parallel branch must be threadsafe: mutates 'this' inside parallel branch
```

## Parallel branch binding cannot forge mut shared from const shared (BIP032 round 27)

```babble
def xs: const shared list of int = freeze(list(1, 2))
parallel (
    def m: mut shared list of int = xs
    def k = 0
) then (
    m.add(99)
    xs.size()
)
```

```error
Cannot transfer const shared to mut shared (parallel binding m)
```
