# BIP078-I1: Scoped const borrowed parallel captures & static DRF

```skip
interpreter-lean: expects a compile-time diagnostic; unsupported: 'import'; unsupported: 'array'
```

## Local mut array captured read-only by par.map and restored to mut after join

```babble
def par = import("std/parallel")
def run = fn (): float -> (
    def q: mut array of float = array of float (8, fn (i: int): float -> (float(i + 1)))
    def out = par.map(0..<8, fn threadsafe (h: int): float -> (q.at(h) * 2.0f))
    q.at(0) = 100.0f
    out.at(7) + q.at(0)
)
assert(run() == 116.0f)
```

## Local mut class holding mut lists and var count captured read-only by par.map

```babble
def par = import("std/parallel")
def C = class () (
    def p: mut list of mut array of float = list()
    var n: int = 0
)
def run = fn (): float -> (
    def c = C()
    c.p.add(array of float (2, init: 3.0f))
    c.n = 1
    def out = par.map(0..<2, fn threadsafe (i: int): float -> (c.p.at(0).at(i) + float(c.n)))
    c.n = 9
    out.at(1) + float(c.n)
)
assert(run() == 13.0f)
```

## Const borrowed Send parameter captured read-only by par.map

```babble
def par = import("std/parallel")
def sumPar = fn (q: array of float): float -> (
    def out = par.map(0..<q.size(), fn threadsafe (i: int): float -> (q.at(i) * 2.0f))
    out.at(0) + out.at(1)
)
def a: mut array of float = array of float (2, init: 3.5f)
assert(sumPar(a) == 14.0f)
a.at(0) = 10.0f
assert(sumPar(a) == 27.0f)
```

## Method fn mut captures mut this as scoped const borrowed inside par.map

```babble
def par = import("std/parallel")
def C = class () (
    def a: mut array of int = array of int (4, init: 5)
    var k: int = 2
    def sum = fn mut (): int -> (
        def out = par.map(0..<4, fn threadsafe (i: int): int -> (this.a.at(i) + this.k))
        this.k = 10
        out.at(0) + this.k
    )
)
assert(C().sum() == 17)
```

## User-defined threadsafe HOF with borrowed fn threadsafe supports scoped const borrow

```babble
def myPar = fn threadsafe (n: int, f: borrowed fn threadsafe (int): int): int -> (
    var s = 0
    for i in 0..<n do (s += f(i))
    s
)
def run = fn (): int -> (
    def b: mut array of int = array of int (4, fn (i: int): int -> (i + 1))
    def t = myPar(4, fn threadsafe (i: int): int -> (b.at(i)))
    b.at(0) = 99
    t + b.at(0)
)
assert(run() == 109)
```

## Named local threadsafe callback is not CSEd across outer mutation at -O2

```babble
def myPar = fn threadsafe (n: int, f: borrowed fn threadsafe (int): int): int -> (
    var s = 0
    for i in 0..<n do (s += f(i))
    s
)
def run = fn (): int -> (
    def q: mut array of int = array of int (4, init: 1)
    def f = fn threadsafe (i: int): int -> (q.at(i))
    def a = myPar(4, f)
    q.at(0) = 99
    def b = myPar(4, f)
    a * 1000 + b
)
assert(run() == 4102)
```

## Scoped const borrowed capture cannot be mutated inside threadsafe callback

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def bad = fn (): void -> (
    def q: mut array of float = array of float (4)
    def _ = par.map(0..<4, fn threadsafe (i: int): float -> (
        q.at(i) = 1.0f
        q.at(i)
    ))
)
```

```diagnostic
error[E0306]: No applicable overload of par.map for (range of int(0..3), fn threadsafe (i: int): float): candidates are (U: Send) threadsafe calling f (r: range of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (xs: list of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (arr: array of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of long, f: fn threadsafe (p0: long): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of double, f: fn threadsafe (p0: double): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of float, f: fn threadsafe (p0: float): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of byte, f: fn threadsafe (p0: byte): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of short, f: fn threadsafe (p0: short): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of char, f: fn threadsafe (p0: char): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of bool, f: fn threadsafe (p0: bool): shared U, threads: int = ..., chunkSize: int = ...)
  --> <input>:4:13
   |
 4 | |     def _ = par.map(0..<4, fn threadsafe (i: int): float -> (
 5 | |         q.at(i) = 1.0f
 6 | |         q.at(i)
 7 | |     ))
   | |^

error[E0301]: Function violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:28
   |
 4 | |     def _ = par.map(0..<4, fn threadsafe (i: int): float -> (
 5 | |         q.at(i) = 1.0f
 6 | |         q.at(i)
 7 | |     ))
   | |^

error[E0301]: Cannot mutate external object in pure function (indexed assignment .at()): mark function as io
  --> <input>:5:9
   |
 5 |         q.at(i) = 1.0f
   |         ^^^^^^^^^^^^^^

error[E0306]: Cannot assign to .at() through const borrowed reference
  --> <input>:5:9
   |
 5 |         q.at(i) = 1.0f
   |         ^^^^^^^^^^^^^^
```

## Scoped const borrowed capture conflicts with mutable argument to par.fill

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def bad = fn (): void -> (
    def q: mut array of int = array of int (4)
    par.fill(q, fn threadsafe (i: int): int -> (q.at(0) + i))
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target q aliases argument fnthreadsafe(i:int):int->(q.at(0)+i)
  --> <input>:4:17
   |
 4 |     par.fill(q, fn threadsafe (i: int): int -> (q.at(0) + i))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Transitive alias of scoped const borrowed capture conflicts with mutable argument

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def bad = fn (): void -> (
    def q: mut array of int = array of int (4)
    def alias: mut array of int = q
    par.fill(alias, fn threadsafe (i: int): int -> (q.at(0) + i))
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target alias aliases argument fnthreadsafe(i:int):int->(q.at(0)+i)
  --> <input>:5:21
   |
 5 |     par.fill(alias, fn threadsafe (i: int): int -> (q.at(0) + i))
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Class fields this.a and this.b may alias and are rejected against par.fill

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def Box = class (def a: mut array of int, def b: mut array of int) (
    def race = fn mut (): void -> (
        def p: mut array of int = this.a
        def q: mut array of int = this.b
        par.fill(p, fn threadsafe (i: int): int -> (q.at(0) + i))
    )
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target p aliases argument q
  --> <input>:6:21
   |
 6 |         par.fill(p, fn threadsafe (i: int): int -> (q.at(0) + i))
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Parallel fill with mut unique dst and const borrowed param succeeds soundly

```babble
def par = import("std/parallel")
def work = fn (q: array of int, dst: mut unique array of int): mut unique array of int -> (
    par.fill(dst, fn threadsafe (i: int): int -> (q.at(i) + 10))
    move(dst)
)
def q = array of int (4, fn (i: int): int -> (i))
def out = work(q, array of int (4))
assert(out.at(0) == 10 and out.at(3) == 13)
```

## Non-unique mut param dst may alias const borrowed param q in parallel fill

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def work = fn (q: array of int, dst: mut array of int): void -> (
    par.fill(dst, fn threadsafe (i: int): int -> (q.at(0) + i))
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target dst aliases argument q
  --> <input>:3:19
   |
 3 |     par.fill(dst, fn threadsafe (i: int): int -> (q.at(0) + i))
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## User-defined threadsafe opaque HOF rejects aliased mutable argument against scoped capture

```babble
# skip babblebabble: expects a front-end error
def myPar = fn threadsafe (dst: mut array of int, f: borrowed fn threadsafe (int): int): void -> (
    for i in 0..<dst.size() do (dst.at(i) = f(i))
)
def bad = fn (): void -> (
    def q: mut array of int = array of int (4)
    myPar(q, fn threadsafe (i: int): int -> (q.at(0) + i))
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target q aliases argument fnthreadsafe(i:int):int->(q.at(0)+i)
  --> <input>:6:14
   |
 6 |     myPar(q, fn threadsafe (i: int): int -> (q.at(0) + i))
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-threadsafe io HOF cannot grant scoped const borrow to threadsafe callback

```babble
# skip babblebabble: expects a front-end error
def raceHof = fn io (f: borrowed fn threadsafe (int): int): int -> (f(0))
def bad = fn io (): int -> (
    def q: mut array of int = array of int (4)
    raceHof(fn threadsafe (i: int): int -> (q.at(i)))
)
```

```diagnostic
error[E0201]: Function declared threadsafe violates threadsafe guarantee
  --> <input>:4:13
   |
 4 |     raceHof(fn threadsafe (i: int): int -> (q.at(i)))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:4:13
   |
 4 |     raceHof(fn threadsafe (i: int): int -> (q.at(i)))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Type error: expected threadsafe (p0: int): int, got volatile (i: int): int
  --> <input>:4:13
   |
 4 |     raceHof(fn threadsafe (i: int): int -> (q.at(i)))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Local alias of module global cannot be scoped-borrowed into par.map

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def g: mut array of int = array of int (4)
def bad = fn io (): list of int -> (
    def q: mut array of int = g
    par.map(0..<4, fn threadsafe (i: int): int -> (q.at(i)))
)
```

```diagnostic
error[E0306]: Scoped threadsafe callback cannot borrow external/global variable 'q'
  --> <input>:5:20
   |
 5 |     par.map(0..<4, fn threadsafe (i: int): int -> (q.at(i)))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Inline par.map inside parallel branch cannot race with sibling move of unique q

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def bad = fn (): int -> (
    def q = array of int (4, init: 1)
    parallel (
        def a = par.map(0..<4, fn threadsafe (i: int): int -> (q.at(i)))
        def b = (def x = move(q); x.at(0) = 99; 0)
    ) then (a.at(0) + b)
)
```

```diagnostic
error[E0201]: Cannot move 'q' in parallel while another branch also uses it
  --> <input>:6:17
   |
 6 |         def b = (def x = move(q); x.at(0) = 99; 0)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Named local threadsafe callback inside parallel branch cannot race with sibling move of unique q

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def bad = fn (): int -> (
    def q = array of int (4, init: 1)
    def f = fn threadsafe (i: int): int -> (q.at(i))
    parallel (
        def a = par.map(0..<4, f)
        def b = (def x = move(q); x.at(0) = 99; 0)
    ) then (a.at(0) + b)
)
```

```diagnostic
error[E0201]: Cannot move 'q' in parallel while another branch also uses it
  --> <input>:7:17
   |
 7 |         def b = (def x = move(q); x.at(0) = 99; 0)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'f' without move
  --> <input>:7:17
   |
 7 |         def b = (def x = move(q); x.at(0) = 99; 0)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Escaping fn threadsafe closure still cannot capture local mut array

```babble
# skip babblebabble: expects a front-end error
def bad = fn (): fn threadsafe (int): int -> (
    def q: mut array of int = array of int (4)
    fn threadsafe (i: int): int -> (q.at(i))
)
```

```diagnostic
error[E0201]: Function declared threadsafe violates threadsafe guarantee
  --> <input>:3:5
   |
 3 |     fn threadsafe (i: int): int -> (q.at(i))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:3:5
   |
 3 |     fn threadsafe (i: int): int -> (q.at(i))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Type error: expected threadsafe (p0: int): int, got volatile (i: int): int
  --> <input>:3:5
   |
 3 |     fn threadsafe (i: int): int -> (q.at(i))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Scoped const borrowed capture cannot escape via callback return value

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def bad = fn (): list of array of int -> (
    def q: mut array of int = array of int (4)
    par.map(0..<2, fn threadsafe (i: int): array of int -> (q))
)
```

```diagnostic
error[E0306]: No applicable overload of par.map for (range of int(0..1), fn threadsafe (i: int): array of int): candidates are (U: Send) threadsafe calling f (r: range of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (xs: list of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (arr: array of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of long, f: fn threadsafe (p0: long): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of double, f: fn threadsafe (p0: double): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of float, f: fn threadsafe (p0: float): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of byte, f: fn threadsafe (p0: byte): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of short, f: fn threadsafe (p0: short): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of char, f: fn threadsafe (p0: char): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of bool, f: fn threadsafe (p0: bool): shared U, threads: int = ..., chunkSize: int = ...)
  --> <input>:4:5
   |
 4 |     par.map(0..<2, fn threadsafe (i: int): array of int -> (q))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reassigned local var cannot be captured by scoped threadsafe callback

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def bad = fn (): list of int -> (
    var x = 1
    x = 2
    par.map(0..<2, fn threadsafe (i: int): int -> (x + i))
)
```

```diagnostic
error[E0306]: No applicable overload of par.map for (range of int(0..1), fn (i: int): int): candidates are (U: Send) threadsafe calling f (r: range of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (xs: list of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (arr: array of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of long, f: fn threadsafe (p0: long): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of double, f: fn threadsafe (p0: double): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of float, f: fn threadsafe (p0: float): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of byte, f: fn threadsafe (p0: byte): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of short, f: fn threadsafe (p0: short): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of char, f: fn threadsafe (p0: char): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of bool, f: fn threadsafe (p0: bool): shared U, threads: int = ..., chunkSize: int = ...)
  --> <input>:5:5
   |
 5 |     par.map(0..<2, fn threadsafe (i: int): int -> (x + i))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Function declared threadsafe violates threadsafe guarantee
  --> <input>:5:20
   |
 5 |     par.map(0..<2, fn threadsafe (i: int): int -> (x + i))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Module-level mut global cannot be scoped-borrowed inside a function

```babble
# skip babblebabble: expects a front-end error
def par = import("std/parallel")
def g: mut array of int = array of int (4)
def bad = fn (): list of int -> (
    par.map(0..<4, fn threadsafe (i: int): int -> (g.at(i)))
)
```

```diagnostic
error[E0306]: No applicable overload of par.map for (range of int(0..3), fn (i: int): int): candidates are (U: Send) threadsafe calling f (r: range of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (xs: list of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (T: Sync, U: Send) threadsafe calling f (arr: array of borrowed T, f: fn threadsafe (p0: T): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of int, f: fn threadsafe (p0: int): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of long, f: fn threadsafe (p0: long): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of double, f: fn threadsafe (p0: double): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of float, f: fn threadsafe (p0: float): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of byte, f: fn threadsafe (p0: byte): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of short, f: fn threadsafe (p0: short): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of char, f: fn threadsafe (p0: char): shared U, threads: int = ..., chunkSize: int = ...), (U: Send) threadsafe calling f (arr: array of bool, f: fn threadsafe (p0: bool): shared U, threads: int = ..., chunkSize: int = ...)
  --> <input>:4:5
   |
 4 |     par.map(0..<4, fn threadsafe (i: int): int -> (g.at(i)))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Function declared threadsafe violates threadsafe guarantee
  --> <input>:4:20
   |
 4 |     par.map(0..<4, fn threadsafe (i: int): int -> (g.at(i)))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:4:20
   |
 4 |     par.map(0..<4, fn threadsafe (i: int): int -> (g.at(i)))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
