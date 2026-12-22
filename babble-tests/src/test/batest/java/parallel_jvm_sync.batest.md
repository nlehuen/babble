# JVM concurrent axioms and Send/Sync interop

References: `BIP043-I2`, `BIP043-I3` (curated Java `send`/`sync`/`threadsafe` axioms for `Atomic*`, `ConcurrentHashMap`, `StringBuilder`, `StringBuffer`, and non-`Send` `ThreadLocal`).

```skip
interpreter-lean: unsupported: 'parallel'; expects a front-end error; stuck: No such name: import; stuck: No such name: java; unsupport...
```

## Reject non-Send ThreadLocal where Send bound is required

```babble
# skip babblebabble: expects a front-end error
def acceptSend of (T: Send) = fn (v: T): int -> (1)
def tl = java.lang.ThreadLocal of int ()
acceptSend(tl)
```

```diagnostic
error[E0205]: Type error: type argument java.lang.ThreadLocal(int) does not satisfy bound Send
  --> <input>:3:1
   |
 3 | acceptSend(tl)
   | ^^^^^^^^^^^^^^
```

## Reject capturing non-Sync StringBuilder in parallel branch

```babble
# skip babblebabble: expects a front-end error
def sb = java.lang.StringBuilder()
def sb2: mut shared java.lang.StringBuilder = sb
parallel (
    def a = sb.length()
    def b = sb2.length()
) then (a + b)
```

```diagnostic
error[E0201]: Parallel branch must be threadsafe: captures non-Sync variable 'sb'
  --> <input>:4:13
   |
 4 |     def a = sb.length()
   |             ^^^^^^^^^^^

error[E0201]: Parallel branch must be threadsafe: captures non-Sync variable 'sb2'
  --> <input>:5:13
   |
 5 |     def b = sb2.length()
   |             ^^^^^^^^^^^^
```

## Curated Sync AtomicInteger and ConcurrentHashMap work in parallel

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.concurrent.atomic.AtomicInteger
def par = import("std/parallel")
def counter = java.util.concurrent.atomic.AtomicInteger(0)
def cmap = java.util.concurrent.ConcurrentHashMap of (int, int) ()
par.forEach(0..<16, fn io threadsafe (i: int): null -> (
    counter.incrementAndGet()
    cmap.put(i, i * i)
    null
), threads: 4)
assert(counter.get() == 16 and cmap.size() == 16 and cmap.get(7) == 49)
```

## Curated Sync StringBuffer works across parallel branches

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.StringBuffer
def buf = java.lang.StringBuffer()
parallel (
    def a = (buf.append("a"); 1)
    def b = (buf.append("b"); 2)
) then (
    assert(a + b == 3 and buf.length() == 2)
)
```

## Returning outer Sync AtomicInteger from parallel branch is allowed

```babble
# skip babblebabble: expects front-end warnings
# skip wasm: not portable: java.util.concurrent.atomic.AtomicInteger
def ai = java.util.concurrent.atomic.AtomicInteger(10)
def out = parallel (
    def a = (ai.addAndGet(5); ai)
    def b = ai.addAndGet(3)
) then (a.get() + (b - b))
assert(out == 18)
```

```diagnostic
warning[W0013]: Identical operands on '-' ('b')
  --> <input>:5:20
   |
 5 | ) then (a.get() + (b - b))
   |                    ^^^^^ both operands of '-' are identical
```

## Generic record with mut field is Sync when type argument is Sync

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.concurrent.atomic.AtomicInteger
def MutHold of T = record (x: mut T)
def okSync of (U: Sync) = fn (v: U): int -> (1)
assert(okSync(MutHold(java.util.concurrent.atomic.AtomicInteger(1))) == 1)
```

## Generic record with mut field is not Sync when type argument is non-Sync

```babble
# skip babblebabble: expects a front-end error
def MutHold of T = record (x: mut T)
def okSync of (U: Sync) = fn (v: U): int -> (1)
okSync(MutHold(list(1)))
```

```diagnostic
error[E0205]: Type error: type argument MutHold(list(int)) does not satisfy bound Sync
  --> <input>:3:1
   |
 3 | okSync(MutHold(list(1)))
   | ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Checked IOException from parallel branch propagates unwrapped to catch

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.io.IOException
def ok = try (
    parallel (
        def _a = (throw java.io.IOException("io-fail"))
        def b = 1
    ) then (b == 0)
) catch e: java.io.IOException (e.getMessage() == "io-fail")
assert(ok)
```

## Concurrent named arguments in parallel map

```babble
def sub = fn (x: int, y: int): int -> (x - y)
def par = import("std/parallel")
def named = par.map(0..<32, fn (i: int): int -> (sub(y: i, x: 100)))
assert(named.get(0) == 100 and named.get(31) == 69)
```

## Concurrent local enum creation in parallel map

```babble
def pick = fn (n: int): int -> (
    def C = enum ( def R; def G; def B )
    def c = if n % 3 == 0 then (C.R) else if n % 3 == 1 then (C.G) else (C.B)
    match c case C.R then (10) case C.G then (20) case C.B then (30)
)
def par = import("std/parallel")
def r = par.map(0..<32, pick)
assert(r.get(0) == 10 and r.get(1) == 20 and r.get(2) == 30)
```

## Worker branch division by zero propagates cleanly

```babble
def zero = 0
parallel (
    def _a = 1
    def _b = 1 // zero
)
```

```error
java.lang.ArithmeticException: / by zero
```
