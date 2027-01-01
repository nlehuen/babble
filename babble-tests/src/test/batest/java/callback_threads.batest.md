# Callbacks given to Java

References: `BIP054-D9`, `BIP054-D10` (`CallbackLifetimes`, `SharedCaptures`).

A Java method may keep a callback and run it on another thread, unless its bytecode shows that it only runs the callback before it returns, or an axiom says so.

```skip
babblebabble: uses Java classes
interpreter-lean: stuck: No such name: java; expects a front-end error
```

## A thread may not capture a list

```babble
def xs = list(1)
def t = java.lang.Thread(fn io () -> (xs.add(2); null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:2:26
   |
 2 | def t = java.lang.Thread(fn io () -> (xs.add(2); null))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A thread may not write a captured variable

```babble
var n = 0
def t = java.lang.Thread(fn io () -> (n += 1; null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it writes captured variable 'n'
  --> <input>:2:26
   |
 2 | def t = java.lang.Thread(fn io () -> (n += 1; null))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A captured function counts for what it captures itself

```babble
var n = 0
def bump = fn io () -> (n += 1; null)
def t = java.lang.Thread(fn io () -> (bump(); null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it writes captured variable 'n'
  --> <input>:3:26
   |
 3 | def t = java.lang.Thread(fn io () -> (bump(); null))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A local function of the callback counts for what it captures itself

```babble
def xs = list(1)
def t = java.lang.Thread(fn io () -> (
    def add = fn io () -> (xs.add(2); null)
    add()
    null
))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:2:26
   |
 2 | | def t = java.lang.Thread(fn io () -> (
 3 | |     def add = fn io () -> (xs.add(2); null)
 4 | |     add()
 5 | |     null
 6 | | ))
   | |^
```

## A method called by the callback counts for what it captures itself

```babble
def xs = list(1)
def Adder = class () ( def add = fn io () -> (xs.add(2); null) )
def t = java.lang.Thread(fn io () -> (Adder().add(); null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:3:26
   |
 3 | def t = java.lang.Thread(fn io () -> (Adder().add(); null))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## An object's method may not run on a thread while the object can change

```babble
def Count = class () (
    var n = 0
    def run = fn mut () -> (this.n += 1; null)
)
def c = Count()
def t = java.lang.Thread(c.run)
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures 'this', whose type is not Sync
  --> <input>:6:26
   |
 6 | def t = java.lang.Thread(c.run)
   |                          ^^^^^
```

## An object that is a Runnable needs a Sync type

```babble
def Job = class () implements java.lang.Runnable (
    var n = 0
    def run = fn mut () -> (this.n += 1; null)
)
def t = java.lang.Thread(Job())
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures 'this', whose type is not Sync
  --> <input>:5:26
   |
 5 | def t = java.lang.Thread(Job())
   |                          ^^^^^
```

## A function parameter needs a threadsafe type

```babble
def start = fn io (f: shared fn io (): null) -> (
    java.lang.Thread(f)
    null
)
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it is a function whose type does not say 'threadsafe'
  --> <input>:2:22
   |
 2 |     java.lang.Thread(f)
   |                      ^
```

## A function converted to a Java interface first is still followed

```babble
def xs = list(1)
def r: mut shared java.lang.Runnable = fn io () -> (xs.add(2); null)
def s = java.lang.Runnable(fn io () -> (xs.add(2); null))
def t = java.lang.Thread(r)
def u = java.lang.Thread(s)
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:4:26
   |
 4 | def t = java.lang.Thread(r)
   |                          ^

error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:5:26
   |
 5 | def u = java.lang.Thread(s)
   |                          ^
```

## Executors, futures and parallel streams follow the same rule

```babble
def xs = list(1)
def C = java.util.concurrent.CompletableFuture
C.runAsync(fn io () -> (xs.add(2); null))
java.lang.Thread.ofVirtual().start(fn io () -> (xs.add(3); null))
xs.parallelStream().forEach(fn io (x: int) -> (xs.add(x); null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: C.runAsync may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:3:12
   |
 3 | C.runAsync(fn io () -> (xs.add(2); null))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0311]: Callback must be threadsafe: java.lang.Thread.ofVirtual().start may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:4:36
   |
 4 | java.lang.Thread.ofVirtual().start(fn io () -> (xs.add(3); null))
   |                                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0311]: Callback must be threadsafe: xs.parallelStream().forEach may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:5:29
   |
 5 | xs.parallelStream().forEach(fn io (x: int) -> (xs.add(x); null))
   |                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A function of another module counts for what it captures itself

```babble
# babble module=counters.ba
def cache = list(1)
export def touch = fn io (): null -> (cache.add(1); null)
export def quiet = fn io (): null -> (println("quiet"); null)
```

```babble
def m = import("counters.ba")
def t = java.lang.Thread(m.quiet)
def u = java.lang.Thread(m.touch)
def v = java.lang.Thread(fn io () -> (m.touch(); null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'cache', whose type is not Sync
  --> <input>:3:26
   |
 3 | def u = java.lang.Thread(m.touch)
   |                          ^^^^^^^

error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it calls a function that captures variable 'cache', whose type is not Sync
  --> <input>:4:26
   |
 4 | def v = java.lang.Thread(fn io () -> (m.touch(); null))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Static members and exports count as captures

```babble
# babble module=shared.ba
export def cache = list(1)
export def limit = 3
```

```babble
def m = import("shared.ba")
def Log = class () () static (
    def lines = list("a")
    def name = "log"
)
def Thread = java.lang.Thread
def a = Thread(fn io () -> (Log.lines.add("b"); null))
def b = Thread(fn io () -> (m.cache.add(1); null))
def fine = Thread(fn io () -> (println(Log.name); println(m.limit); null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: Thread may run it on another thread, and it uses 'lines', whose type is not Sync
  --> <input>:7:16
   |
 7 | def a = Thread(fn io () -> (Log.lines.add("b"); null))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0311]: Callback must be threadsafe: Thread may run it on another thread, and it uses 'cache', whose type is not Sync
  --> <input>:8:16
   |
 8 | def b = Thread(fn io () -> (m.cache.add(1); null))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Every alternative of an overload counts

```babble
def xs = list(1)
def both = overload(fn io (): null -> (null), fn io (x: int): null -> (xs.add(x); null))
def c = java.lang.Thread(both)
def d = java.lang.Thread(fn io () -> (both(); null))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:3:26
   |
 3 | def c = java.lang.Thread(both)
   |                          ^^^^

error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:4:26
   |
 4 | def d = java.lang.Thread(fn io () -> (both(); null))
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A cast does not hide what the function captures

```babble
def xs = list(1)
def r: mut shared java.lang.Runnable = fn io () -> (xs.add(2); null)
def t = java.lang.Thread(r as mut shared java.lang.Runnable)
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.lang.Thread may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:3:26
   |
 3 | def t = java.lang.Thread(r as mut shared java.lang.Runnable)
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A thread may share thread-safe objects and call any Java code

```babble
# skip wasm: not portable: java.*
def n = java.util.concurrent.atomic.AtomicInteger(0)
def t = java.lang.Thread(fn io () -> (
    def own = list(1, 2)
    own.add(3)
    n.addAndGet(own.size())
    println("in " + java.lang.Thread.currentThread().isAlive())
    null
))
t.start()
t.join()
println(n.get())
```

```stdout
in true
3
```

## A threadsafe function parameter may run on a thread

```babble
# skip wasm: not portable: java.*
def start = fn io (f: shared fn threadsafe (): null) -> (
    def t = java.lang.Thread(f)
    t.start()
    t.join()
)
start(fn threadsafe () -> (null))
```

## A method that only runs the callback during the call accepts any capture

```babble
# skip wasm: not portable: java.*
def xs = list(1)
var n = 0
java.util.Optional.of(3).ifPresent(fn io (x: int) -> (xs.add(x); n += x; null))
assert(xs.size() == 2 and n == 3)
def m = java.util.HashMap of (string, int) ()
m.computeIfAbsent("k", fn io (k: string) -> (xs.add(4); 5))
assert(xs.size() == 3 and m.get("k") == 5)
```

## Combining two functions keeps them on this thread

```babble
# skip wasm: not portable: java.*
def xs = list(1)
def add: mut shared java.util.function.IntConsumer = fn io (x: int) -> (xs.add(x); null)
def both = add.andThen(fn io (x: int) -> (xs.add(x + 1); null))
both.accept(7)
assert(xs.size() == 3)
```

## A callback that ends with the call may use borrowed values

```babble
# skip wasm: not portable: java.*
def fill = fn io (xs: mut list of int, f: fn io (): null) -> (
    java.util.Optional.of(3).ifPresent(fn io (x: int) -> (xs.add(x); f(); null))
)
def xs = list(1)
def ys = list(1)
fill(xs, fn io () -> (ys.add(4); null))
assert(xs.size() == 2 and ys.size() == 2)
```

## What such a callback returns may still escape

```babble
def leak = fn io (xs: list of int): any -> (
    java.util.Optional.of(1).map(fn volatile (x: int) -> (xs)).get()
)
```

```diagnostic
error[E0304]: Borrowed parameter xs escapes via callback return: mark parameter as shared xs
  --> <input>:2:34
   |
 2 |     java.util.Optional.of(1).map(fn volatile (x: int) -> (xs)).get()
   |                                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Java may run a stored function on another thread later

```babble
def xs = list(1)
def job = java.util.concurrent.FutureTask of int (fn io (): int -> (xs.add(1); 1))
```

```diagnostic
error[E0311]: Callback must be threadsafe: java.util.concurrent.FutureTaskofint may run it on another thread, and it captures variable 'xs', whose type is not Sync
  --> <input>:2:51
   |
 2 | def job = java.util.concurrent.FutureTask of int (fn io (): int -> (xs.add(1); 1))
   |                                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Java classes whose structure is immutable may cross threads

```babble
# skip wasm: not portable: java.*
def day = java.time.LocalDate.of(2026, 1, 2)
def keep = fn io (d: mut shared java.time.LocalDate) -> (d.getYear())
def frozen: const shared java.time.LocalDate = day
def t = java.lang.Thread(fn io () -> (println(day.getYear()); null))
t.start()
t.join()
println(keep(frozen))
```

```stdout
2026
2026
```
