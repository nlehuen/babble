# Higher-order function callback-effect forwarding (`fn calling f`), subtyping, bound-method mut, and escape...

References: BIP017 (BIP017-D1..D6), BIP016

```babble
# babble preamble
def apply = fn calling f (f: fn (x: int): int, v: int): int -> (f(v))
def pipe2 = fn calling (f, g) (v: int, f: fn (x: int): int, g: fn (x: int): int): int -> (g(f(v)))
def mapList of (T, R) = fn calling f (xs: list of T, f: fn (x: T): shared R): mut unique list of R -> (
    def out = list of R ()
    for x in xs do ( out.add(f(x)) )
    out
)
def IntSeq = interface ( def forEach: fn calling f (f: fn (x: int): any?) )
def RangeSeq = class (def n: int) implements IntSeq (
    def forEach = fn calling f (f: fn (x: int): any?) -> (
        var i: int = 0
        while i < this.n do ( f(i); i += 1 )
    )
)
def IntBuf = class () (
    var total: int = 0
    def append = fn mut (x: int) -> ( this.total += x )
)
```

```skip
interpreter-lean: expects a front-end error; unsupported: 'list'
```

## Case 1

```babble
def pureUse = fn (x: int): int -> (apply(fn (n: int): int -> (n * 2), x))
var g: int = 10
g = 20
def volUse = fn volatile (x: int): int -> (apply(fn volatile (n: int): int -> (n + g), x))
assert(pureUse(5) == 10)
assert(volUse(5) == 25)
```

## Case 2

```babble
def ioUse = fn io (x: int): int -> (apply(fn io (n: int): int -> (println("io:", n); n + 1), x))
assert(ioUse(1) == 2)
```

```stdout
io:1
```

## Error: Function bad violates pure guarantee (performs I/O or external mutati...

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int): int -> (apply(fn io (n: int): int -> (println(n); n), x))
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:19:11
   |
19 | def bad = fn (x: int): int -> (apply(fn io (n: int): int -> (println(n); n), x))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function bad violates deterministic guarantee: mark function as vola...

```babble
# skip babblebabble: expects a front-end error
var g: int = 1
g = 2
def bad = fn (x: int): int -> (apply(fn volatile (n: int): int -> (n + g), x))
```

```diagnostic
error[E0302]: Function bad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:21:11
   |
21 | def bad = fn (x: int): int -> (apply(fn volatile (n: int): int -> (n + g), x))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 5

```babble
def purePipe = fn (x: int): int -> (pipe2(x, fn (a: int): int -> (a + 1), fn (b: int): int -> (b * 3)))
assert(purePipe(4) == 15)
```

## Case 6

```babble
def logPipe2 = fn io calling (f, g) (v: int, f: fn (x: int): int, g: fn (x: int): int): int -> (
    println("pipe")
    g(f(v))
)
assert(logPipe2(4, fn (a: int): int -> (a + 1), fn (b: int): int -> (b * 2)) == 10)
```

```stdout
pipe
```

## Error: Function bad violates pure guarantee (performs I/O or external mutati... (2)

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int): int -> (pipe2(x, fn (a: int): int -> (a + 1), fn io (b: int): int -> (println(b); b)))
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:19:11
   |
19 | def bad = fn (x: int): int -> (pipe2(x, fn (a: int): int -> (a + 1), fn io (b: int): int -> (println(b); b)))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 8

```babble
def doubled = fn (xs: shared list of int): list of int -> (
    mapList(xs, fn (x: int): int -> (x * 2))
)
def res = doubled((list of int).of(1, 2, 3))
assert(res.get(0) == 2 and res.get(1) == 4 and res.get(2) == 6)
```

## Error: Function bad violates pure guarantee (performs I/O or external mutati... (3)

```babble
# skip babblebabble: expects a front-end error
def bad = fn (xs: shared list of int): list of int -> (
    mapList(xs, fn io (x: int): int -> (println(x); x))
)
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:19:11
   |
19 | | def bad = fn (xs: shared list of int): list of int -> (
20 | |     mapList(xs, fn io (x: int): int -> (println(x); x))
21 | | )
   | |^
```

## Frame-local mutating closure through interface fn calling f

```babble
def sumSeq = fn (seq: IntSeq): int -> (
    var total: int = 0
    seq.forEach(fn (x: int) -> ( total += x ))
    total
)
assert(sumSeq(RangeSeq(5)) == 10)
```

## Bound mutating method buf.append forwarded through interface fn calling f in pure callers

```babble
def collect = fn (seq: IntSeq): int -> (
    def buf = IntBuf()
    seq.forEach(buf.append)
    buf.total
)
def collectInto = fn (seq: IntSeq, out: mut IntBuf) -> ( seq.forEach(out.append) )
def b = IntBuf()
collectInto(RangeSeq(4), b)
assert(collect(RangeSeq(5)) == 10)
assert(b.total == 6)
```

## Error: Cannot mutate parameter out (forwarded mut callback out.append): mar...

```babble
# skip babblebabble: expects a front-end error
def applyToOne = fn calling f (f: fn (x: int): any?) -> (f(1))
def bad = fn (out: IntBuf) -> ( applyToOne(out.append) )
```

```diagnostic
error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:20:33
   |
20 | def bad = fn (out: IntBuf) -> ( applyToOne(out.append) )
   |                                 ^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:20:44
   |
20 | def bad = fn (out: IntBuf) -> ( applyToOne(out.append) )
   |                                            ^^^^^^^^^^
```

## Bound mutating method enforces static exclusivity with receiver

```babble
# skip babblebabble: expects a front-end error
def SelfSeq = class () (
    var total: int = 0
    def append = fn mut (x: int) -> ( this.total += x )
    def forEach = fn calling f (f: fn (x: int): any?) -> ( f(1) )
)
def bad = fn (s: mut SelfSeq) -> ( s.forEach(s.append) )
```

```diagnostic
error[E0306]: Exclusivity error: mut target s aliases argument s
  --> <input>:24:46
   |
24 | def bad = fn (s: mut SelfSeq) -> ( s.forEach(s.append) )
   |                                              ^^^^^^^^
```

## Nested forwarding through direct pass-through and capturing closure

```babble
def wrapDirect = fn calling g (g: fn (x: int): int, v: int): int -> (apply(g, v))
def wrapClosure = fn calling g (g: fn (x: int): int, v: int): int -> (
    var acc: int = 0
    acc = apply(fn (x: int): int -> (g(x) + 1), v)
    acc
)
def pureCaller = fn (v: int): int -> (
    wrapDirect(fn (x: int): int -> (x * 2), v) + wrapClosure(fn (x: int): int -> (x * 3), v)
)
assert(pureCaller(4) == 21)
```

## First-class fn calling f widens to monomorphic pure, volatile, and io HOF types

```babble
def asPure: fn (f: fn (x: int): int, v: int): int = apply
def asVol: fn volatile (f: fn volatile (x: int): int, v: int): int = apply
def asIo: fn io (f: fn io (x: int): int, v: int): int = apply
assert(asPure(fn (x: int): int -> (x + 1), 10) == 11)
assert(asVol(fn volatile (x: int): int -> (x + 2), 10) == 12)
assert(asIo(fn io (x: int): int -> (x + 3), 10) == 13)
```

## First-class fn calling f value preserves polymorphic forwarding when passed as a parameter

```babble
def asPoly: fn calling f (f: fn (x: int): int, v: int): int = apply
def run = fn (h: fn calling f (f: fn (x: int): int, v: int): int): int -> (
    var sum: int = 0
    h(fn (x: int): int -> (sum += x; sum), 7)
)
assert(run(asPoly) == 7)
```

## Error: Type error: expected calling f (f: (x: int): int, v: int): int,...

```babble
# skip babblebabble: expects a front-end error
def mono = fn (f: fn (x: int): int, v: int): int -> (f(v))
def bad: fn calling f (f: fn (x: int): int, v: int): int = mono
```

```diagnostic
error[E0201]: Type error: expected calling f (f: (x: int): int, v: int): int, got (f: (x: int): int, v: int): int
  --> <input>:20:60
   |
20 | def bad: fn calling f (f: fn (x: int): int, v: int): int = mono
   |          ----------------------------------------------- expected type declared here
   |                                                            ^^^^
```

## Error: Type error: expected (f: io (x: int): int, v: int): int, got ca...

```babble
# skip babblebabble: expects a front-end error
def bad: fn (f: fn io (x: int): int, v: int): int = apply
```

```diagnostic
error[E0201]: Type error: expected (f: io (x: int): int, v: int): int, got calling f (f: (x: int): int, v: int): int
  --> <input>:19:53
   |
19 | def bad: fn (f: fn io (x: int): int, v: int): int = apply
   |          ---------------------------------------- expected type declared here
   |                                                     ^^^^^
```

## `with` is a normal identifier (BIP017 uses `calling`), and LocalDate.with works freely

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.time.LocalDate.with
def with = 30
def d = java.time.LocalDate.of(2026, 1, 15).with(java.time.DayOfWeek.MONDAY)
assert(with + d.getDayOfMonth() == 42)
```

## Error: Unknown parameter in calling clause: g

```babble
# skip babblebabble: expects a front-end error
def bad = fn calling g (f: fn (x: int): int): int -> (f(1))
```

```diagnostic
error[E0220]: Unknown parameter in calling clause: g
  --> <input>:19:14
   |
19 | def bad = fn calling g (f: fn (x: int): int): int -> (f(1))
   |              ^^^^^^^^^
```

## Error: Duplicate parameter in calling clause: f

```babble
# skip babblebabble: expects a front-end error
def bad = fn calling (f, f) (f: fn (x: int): int): int -> (f(1))
```

```diagnostic
error[E0102]: Duplicate parameter in calling clause: f
  --> <input>:19:14
   |
19 | def bad = fn calling (f, f) (f: fn (x: int): int): int -> (f(1))
   |              ^^^^^^^^^^^^^^
```

## Error: Parameter in calling clause must be a function: n

```babble
# skip babblebabble: expects a front-end error
def bad = fn calling n (n: int): int -> (n)
```

```diagnostic
error[E0201]: Parameter in calling clause must be a function: n
  --> <input>:19:14
   |
19 | def bad = fn calling n (n: int): int -> (n)
   |              ^^^^^^^^^
```

## Error: Parameter in calling clause must be borrowed: f

```babble
# skip babblebabble: expects a front-end error
def bad = fn calling f (f: shared fn (x: int): int): int -> (f(1))
```

```diagnostic
error[E0306]: Parameter in calling clause must be borrowed: f
  --> <input>:19:14
   |
19 | def bad = fn calling f (f: shared fn (x: int): int): int -> (f(1))
   |              ^^^^^^^^^
```

## Error: Parameter in calling clause must be borrowed: f (2)

```babble
# skip babblebabble: expects a front-end error
def bad = fn calling f (f: unique fn (x: int): int): int -> (f(1))
```

```diagnostic
error[E0306]: Parameter in calling clause must be borrowed: f
  --> <input>:19:14
   |
19 | def bad = fn calling f (f: unique fn (x: int): int): int -> (f(1))
   |              ^^^^^^^^^
```

## A callback in calling captured by a returned plain closure escapes by return

```babble
# skip babblebabble: expects a front-end error
def compose of (A, B, C) = fn calling (f, g) (f: fn (A): B, g: fn (B): C): fn (A): C -> (fn (a: A) -> (g(f(a))))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:19:89
   |
19 | def compose of (A, B, C) = fn calling (f, g) (f: fn (A): B, g: fn (B): C): fn (A): C -> (fn (a: A) -> (g(f(a))))
   |                                                                                         ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Parameter in calling clause escapes via return: remove g from calling
  --> <input>:19:89
   |
19 | def compose of (A, B, C) = fn calling (f, g) (f: fn (A): B, g: fn (B): C): fn (A): C -> (fn (a: A) -> (g(f(a))))
   |                                                                                         ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:19:90
   |
19 | def compose of (A, B, C) = fn calling (f, g) (f: fn (A): B, g: fn (B): C): fn (A): C -> (fn (a: A) -> (g(f(a))))
   |                                                                                          ^^^^^^^^^^^^^^^^^^^^^^

error[E0311]: Type error: expected (p0: A): C, got io (a: A): C
  --> <input>:19:90
   |
19 | def compose of (A, B, C) = fn calling (f, g) (f: fn (A): B, g: fn (B): C): fn (A): C -> (fn (a: A) -> (g(f(a))))
   |                                                                                          ^^^^^^^^^^^^^^^^^^^^^^
```

## Returning a calling callback directly would let it run unaccounted

```babble
# skip babblebabble: expects a front-end error
def leak = fn calling f (f: fn (x: int): int): fn (x: int): int -> (f)
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:19:68
   |
19 | def leak = fn calling f (f: fn (x: int): int): fn (x: int): int -> (f)
   |                                                                    ^^^
```

## compose capturing its callbacks without calling uses shared

```babble
def compose of (A, B, C) = fn (f: shared fn (A): B, g: shared fn (B): C): fn (A): C -> (fn (a: A) -> (g(f(a))))
assert(compose(fn (x: int): int -> (x + 1), fn (x: int): string -> ("v" + x))(41) == "v42")
```

## BIP017-D4: fn io HOF is not implicitly specialized intra-file when given a pure callback

```babble
# skip babblebabble: expects a front-end error
def applyIo = fn io (f: fn io (x: int): int, v: int): int -> (f(v))
def bad = fn (x: int): int -> (applyIo(fn (n: int): int -> (n + 1), x))
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:20:11
   |
20 | def bad = fn (x: int): int -> (applyIo(fn (n: int): int -> (n + 1), x))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## SymbolicEffectSummary: thisFlow (mutThis propagation) and extFlow (external mutation -> io)

```babble
def Cell = class (var v: int) (
    def applySelf = fn mut calling f (f: fn (mut Cell): int): int -> (f(this))
)
def g = Cell(1)
def applyGlobal = fn io calling f (f: fn (mut Cell): int): int -> (f(g))
def inc = fn (c: mut Cell): int -> (c.v += 1; c.v)
def c = Cell(10)
assert(c.applySelf(inc) == 11 and applyGlobal(inc) == 2)
```

## SymbolicEffectSummary: non-borrowed (`shared`) callback parameter propagates shared to HOF arg

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.StringBuilder
def sink: mut list of mut java.lang.StringBuilder = (list of mut java.lang.StringBuilder)()
def passTo = fn calling f (b: mut shared java.lang.StringBuilder, f: fn io (mut shared java.lang.StringBuilder)) -> (f(b))
def keep = fn io (b: mut shared java.lang.StringBuilder) -> (sink.add(b); null)
passTo(java.lang.StringBuilder("hi"), keep)
assert(sink.size() == 1)
```
