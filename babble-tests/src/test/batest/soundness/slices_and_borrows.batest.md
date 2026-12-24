# Slices, scoped parallel borrows, SROA, const-cloning, and narrowing soundness

## Inlined array initializer function keeps loop variable declared

```babble
# skip interpreter-lean: unsupported: 'array'
def make = fn (): slice of int -> (
    def a = array of int (3, fn (i: int): int -> (i + 1))
    a.slice(0, 2)
)
assert(make().size() == 2)
```

## Slice pins backing array against move and freeze

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'array'
def a = array of int (3, init: 1)
def s = a.slice(0, 2)
def f: shared array of int = freeze(a)
assert(s.at(0) + f.at(0) == 2)
```

```diagnostic
error[E0306]: Cannot freeze a: value is borrowed by s
  --> <input>:3:37
   |
 3 | def f: shared array of int = freeze(a)
   |                                     ^
```

## Helper returning mut slice pins backing array against freeze

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'array'
def cut = fn (a: mut array of int): mut slice of int -> (a.sliceMut(0, 2))
def arr = array of int (4, init: 1)
def s = cut(arr)
def f: shared array of int = freeze(arr)
s.at(0) = 9
assert(f.at(0) == 1)
```

```diagnostic
error[E0306]: Cannot freeze arr: value is borrowed by s
  --> <input>:4:37
   |
 4 | def f: shared array of int = freeze(arr)
   |                                     ^^^
```

## Indirect function returning mut slice pins backing array against freeze

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'array'
def cut = fn (a: mut array of int): mut slice of int -> (a.sliceMut(0, 2))
def run = fn (f: fn (mut array of int): mut slice of int, arr: mut unique array of int): int -> (
    def s = f(arr)
    def fr: shared array of int = freeze(arr)
    s.at(0) = 9
    fr.at(0)
)
run(cut, array of int (4, init: 1))
```

```diagnostic
error[E0306]: Cannot freeze arr: value is borrowed by s
  --> <input>:4:42
   |
 4 |     def fr: shared array of int = freeze(arr)
   |                                          ^^^
```

## Interface method returning mut slice pins backing array against freeze

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'array'
def Slicer = interface (def cut: fn (a: mut array of int): mut slice of int)
def Impl = class () implements Slicer (
    def cut = fn (a: mut array of int): mut slice of int -> (a.sliceMut(0, 2))
)
def run = fn (sl: Slicer): int -> (
    def arr = array of int (4, init: 1)
    def s = sl.cut(arr)
    def fr: shared array of int = freeze(arr)
    s.at(0) = 9
    fr.at(0)
)
run(Impl())
```

```diagnostic
error[E0306]: Cannot freeze arr: value is borrowed by s
  --> <input>:8:42
   |
 8 |     def fr: shared array of int = freeze(arr)
   |                                          ^^^

error[E0303]: Cannot mutate parameter sl (indexed assignment .at()): mark parameter as mut sl
  --> <input>:9:5
   |
 9 |     s.at(0) = 9
   |     ^^^^^^^^^^^
```

## Destructured splitAtMut pins backing array against freeze

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'array'
def arr = array of int (4, init: 1)
def (lo, hi) = arr.splitAtMut(2)
def fr: shared array of int = freeze(arr)
lo.at(0) = 9
assert(fr.at(0) + hi.at(0) == 2)
```

```diagnostic
error[E0306]: Cannot freeze arr: value is borrowed by hi
  --> <input>:3:38
   |
 3 | def fr: shared array of int = freeze(arr)
   |                                      ^^^
```

## Slice cannot be stored in class field

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'slice'
def Holder = class (def s: slice of int) ()
```

```diagnostic
error[E0306]: slice of T is always borrowed and cannot be stored in a field or collection: slice of int
  --> <input>:1:28
   |
 1 | def Holder = class (def s: slice of int) ()
   |                            ^^^^^^^^^^^^
```

## Slice cannot escape via returned closure

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'array'
def leak = fn (a: array of int): fn (): int -> (
    def s = a.slice(0, 2)
    fn (): int -> (s.at(0))
)
```

```diagnostic
error[E0304]: Borrowed parameter a escapes via outer binding s: mark parameter as shared a
  --> <input>:2:5
   |
 2 |     def s = a.slice(0, 2)
   |     ^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:3:5
   |
 3 |     fn (): int -> (s.at(0))
   |     ^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Type error: expected (): int, got volatile (): int
  --> <input>:3:5
   |
 3 |     fn (): int -> (s.at(0))
   |     ^^^^^^^^^^^^^^^^^^^^^^^
```

## Exclusivity rejects axpy on aliased slices from same backing array

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'array'
def a = array of float (4, init: 1.0f)
def s = a.sliceMut(0, 4)
s.axpy(2.0f, s)
```

```diagnostic
error[E0306]: Exclusivity error: mut target s aliases argument s
  --> <input>:3:14
   |
 3 | s.axpy(2.0f, s)
   |              ^
```

## Exclusivity rejects forEachChunkMut reading the array being chunked mutably

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'import'
def par = import("std/parallel")
def a = array of int (4, init: 1)
par.forEachChunkMut(a, 2, fn threadsafe (ci: int, chunk: mut slice of int): void -> (
    chunk.at(0) = a.at(3 - ci)
))
```

```diagnostic
error[E0306]: Exclusivity error: mut target a aliases argument fnthreadsafe(ci:int,chunk:mutsliceofint):void->(
chunk.at(0)=a.at(3-ci)
)
  --> <input>:3:27
   |
 3 | | par.forEachChunkMut(a, 2, fn threadsafe (ci: int, chunk: mut slice of int): void -> (
 4 | |     chunk.at(0) = a.at(3 - ci)
 5 | | ))
   | |^
```

## Slice overlapping copyTo preserves memmove semantics both directions

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (5, fn (i: int): int -> (i + 1))
a.slice(0, 4).copyTo(a.sliceMut(1, 5), 0, 0, 4)
assert(a.at(0) == 1 and a.at(1) == 1 and a.at(4) == 4)
def b = array of int (5, fn (i: int): int -> (i + 1))
b.slice(1, 5).copyTo(b.sliceMut(0, 4), 0, 0, 4)
assert(b.at(0) == 2 and b.at(3) == 5 and b.at(4) == 5)
```

## Slice sliceLen rejects integer addition overflow

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (3)
assert(try (a.sliceLen(2147483647, 1); "ok") catch _ ("oob") == "oob")
```

## Compound assignment on at evaluates receiver and index once

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (3, fn (i: int): int -> ((i + 1) * 10))
def getA = fn io (): mut array of int -> (println("r"); a)
def idx = fn io (): int -> (println("i"); 1)
def rhs = fn io (): int -> (println("v"); 5)
getA().at(idx()) += rhs()
println(a.at(1))
```

```stdout
r
i
v
25
```

## Class SROA preserves throwing constructor even when unused

```babble
def Guard = class (def x: int) (init (if this.x < 0 then (throw exception("neg"))))
def runGuard = fn (n: int): int -> (def _g = Guard(n); 42)
assert(try (runGuard(-1)) catch _ (99) == 99)
```

## Class SROA preserves var field mutation before throw in try-catch

```babble
def Acc = class (var total: int) ()
def runAcc = fn (z: int): int -> (
    def acc = Acc(10)
    try (acc.total += 5; acc.total += 100 // z; acc.total) catch _ (acc.total)
)
assert(runAcc(0) == 15)
```

## Const-arg cloning preserves argument side-effect order

```babble
def log = fn io (tag: string, v: int): int -> (println(tag); v)
def calc = fn io (x: int, flag: bool): int -> (println("in"); if flag then (x + 1) else (x * 2))
println(calc(log("a", 10), true))
```

```stdout
a
in
11
```

## Const-arg cloning preserves argument exception precedence

```babble
# skip verifier-lean: Featherweight stuck on an operator on operands outside its types
def boom = fn (x: int, flag: bool): int -> (if flag then (throw exception("callee")) else (x))
def run = fn (z: int): int -> (boom(100 // z, true))
println(try (run(0); "ok") catch e ("" + e))
```

```stdout
java.lang.ArithmeticException: / by zero
```

## Field-chain narrowing invalidated by mutating method call

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a front-end error; unsupported: 'class'
def Box = class (var x: string?) (def clear = fn mut (): void -> (this.x = null))
def b = Box("hi")
if b.x != null then (
    b.clear()
    b.x.length()
)
```

```diagnostic
error[E0212]: Not a scope: b.x
  --> <input>:5:5
   |
 5 |     b.x.length()
   |     ^^^^^^^^^^
```

## Inline ephemeral slice BLAS-1 preserves exact evaluation order on OOB

```babble
# skip interpreter-lean: unsupported: float literal
def a = array of float (4)
def b = array of float (4)
var log = ""
def bump = fn io (t: string, v: float): float -> (log = log + t; v)
try (a.sliceLenMut(0, 4).axpy(bump("A", 1.0f), b.sliceLen(2, 5))) catch _ (log = log + "E")
try (a.sliceLenMut(2, 5).axpy(bump("B", 1.0f), b.sliceLen(0, 4))) catch _ (log = log + "F")
assert(log == "AEF")
```

## Inline OF_ARRAY, OF_RANGE, and computed float/double alpha BLAS-1

```babble
# skip interpreter-lean: unsupported: float literal
def g1 = fn (a: mut array of float, b: array of float, x: mut array of double, y: array of double, k: int): float -> (
  def d = a.asSlice().dot(b.slice(0, 2))
  a.sliceMut(0, 2).axpy(float(k), b.slice(0, 2))
  x.sliceMut(0, 2).axpy(double(k), y.slice(0, 2))
  d + a.get(0) + float(x.get(0))
)
assert(g1(array.of(1f, 2f), array.of(2f, 2f), array.of(1.0, 2.0), array.of(2.0, 4.0), 1) == 12f)
```

## Mixed local, inline, and parameter slice BLAS-1 SROA fallback

```babble
# skip interpreter-lean: unsupported: float literal
def g2 = fn (a: mut array of float, b: array of float, p: slice of float): float -> (
  def sb = b.slice(0, 2)
  a.sliceMut(0, 2).axpy(0.5f, sb)
  a.sliceMut(0, 2).axpy(0.5f, p)
  sb.dot(a.slice(0, 2)) + a.slice(0, 2).dot(p) + sb.dot(p)
)
def v = array.of(2f, 2f)
assert(g2(array.of(1f, 2f), v, v.slice(0, 2)) == 36f)
```
