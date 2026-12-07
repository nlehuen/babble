# JVM concurrent axioms and Send/Sync interop

References: `BIP043-I2`, `BIP043-I3` (curated Java `send`/`sync`/`threadsafe` axioms for `Atomic*`, `ConcurrentHashMap`, `StringBuilder`, `StringBuffer`, and non-`Send` `ThreadLocal`).

## Reject non-Send ThreadLocal where Send bound is required

```babble
def acceptSend = fn of (T: Send) (v: T): int -> (1)
def tl = java.lang.ThreadLocal of int ()
acceptSend(tl)
```

```error
Type error: type argument java.lang.ThreadLocal(int) does not satisfy bound Send
```

## Reject capturing non-Sync StringBuilder in parallel branch

```babble
def sb = java.lang.StringBuilder()
def sb2: mut shared java.lang.StringBuilder = sb
parallel (
    def a = sb.length()
    def b = sb2.length()
) then (a + b)
```

```error
Parallel branch must be threadsafe: captures non-Sync variable 'sb'
```

## Curated Sync AtomicInteger and ConcurrentHashMap work in parallel

```babble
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
def ai = java.util.concurrent.atomic.AtomicInteger(10)
def out = parallel (
    def a = (ai.addAndGet(5); ai)
    def b = ai.addAndGet(3)
) then (a.get() + (b - b))
assert(out == 18)
```

## Generic record with mut field is Sync when type argument is Sync

```babble
def MutHold of T = record (x: mut T) ()
def okSync = fn of (U: Sync) (v: U): int -> (1)
assert(okSync(MutHold(java.util.concurrent.atomic.AtomicInteger(1))) == 1)
```

## Generic record with mut field is not Sync when type argument is non-Sync

```babble
def MutHold of T = record (x: mut T) ()
def okSync = fn of (U: Sync) (v: U): int -> (1)
okSync(MutHold(list(1)))
```

```error
Type error: type argument MutHold(list(int)) does not satisfy bound Sync
```
