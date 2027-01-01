# Effects, Capabilities, Ownership, and Termination Diagnostics (`E03xx`)

## E0301: io effect in pure context

A function without the `io` effect modifier performed I/O or called an `io` function. Mark the enclosing function as `fn io`.

### Failing example

```babble fail=E0301
def greet = fn (): null -> (
    println("hello")
)
```

### Fixed example

```babble ok
def greet = fn io (): null -> (
    println("hello")
)
```

## E0302: volatile effect in pure context

A deterministic function invoked a `volatile` operation (such as wall-clock time, randomness, or constructing a Java `Exception`). Mark the function as `fn volatile` or `fn io`.

### Failing example

```babble fail=E0302
var counter = 0
def readCounter = fn (): int -> ( counter )
```

### Fixed example

```babble ok
var counter = 0
def readCounter = fn volatile (): int -> ( counter )
readCounter()
```

## E0303: Mutation of non-mut or read-only target

Code mutated a receiver or parameter that was not declared `mut`.

### Failing example

```babble fail=E0303
def Counter = class (var n: int) (
    def inc = fn (): int -> (
        this.n = this.n + 1
        this.n
    )
)
```

### Fixed example

```babble ok
def Counter = class (var n: int) (
    def inc = fn mut (): int -> (
        this.n = this.n + 1
        this.n
    )
)
Counter(0).inc()
```

## E0304: shared capture or escape violation

A `shared` closure or value attempted to capture or store a mutable non-`shared` reference.

### Failing example

```babble fail=E0304
def f = fn shared (): int -> ( 1 )
```

### Fixed example

```babble ok
def Box = record (n: int) (
    def self = fn shared (): shared Box -> ( this )
)
Box(1).self().n
```

## E0305: Use after move of unique value

A `unique` binding was read or moved again after ownership had already been transferred via `move(...)`.

### Failing example

```babble fail=E0305
def Box = class (var n: int)
def take = fn (b: unique Box): int -> ( b.n )
def b: unique Box = Box(1)
def x = take(move(b))
b.n
```

### Fixed example

```babble ok
def Box = class (var n: int)
def take = fn (b: unique Box): int -> ( b.n )
def b: unique Box = Box(1)
take(move(b))
```

## E0306: Aliasing or borrow-conflict violation

Two arguments to a call aliased the same mutable reference while at least one parameter required exclusive `mut` access.

### Failing example

```babble fail=E0306
def Box = class (var n: int)
def bumpBoth = fn (a: mut Box, b: mut Box): int -> (
    a.n = a.n + 1
    b.n = b.n + 1
    a.n
)
def x = Box(0)
bumpBoth(x, x)
```

### Fixed example

```babble ok
def Box = class (var n: int)
def bumpBoth = fn (a: mut Box, b: mut Box): int -> (
    a.n = a.n + 1
    b.n = b.n + 1
    a.n
)
bumpBoth(Box(0), Box(0))
```

## E0307: nothrow function may throw

A function declared `nothrow` contains an operation that may throw an exception (such as integer division by an unknown denominator or an explicit `throw`).

### Failing example

```babble fail=E0307
def div = fn nothrow (a: int, b: int): int -> ( a // b )
```

### Fixed example

```babble ok
def half = fn nothrow (a: int): int -> ( a // 2 )
half(10)
```

## E0308: Non-terminating recursion or loop

A function or loop without `forever (...)` is statically detected as non-terminating.

### Failing example

```babble fail=E0308
def spin = fn (): int -> ( recurse() )
```

### Fixed example

```babble ok
def countdown = fn (n: int): int -> (
    if n <= 0 then ( 0 ) else ( recurse(n - 1) )
)
countdown(3)
```

## E0309: Algebraic property contract violation

An algebraic modifier (`associative`, `commutative`, `idempotent`, `injective`, `monotone`) was applied to a function whose signature does not match the property's requirements.

### Failing example

```babble fail=E0309
def bad = fn associative (x: int): int -> ( x )
```

### Fixed example

```babble ok
def add = fn associative commutative (a: int, b: int): int -> ( a + b )
add(1, 2)
```

## E0310: Top-level io disallowed

A module or script evaluated with top-level I/O disabled performed an `io` call at module top level. Move I/O inside an `io` function or allow top-level I/O.

### Fixed example

```babble ok
def main = fn io (): null -> ( println("ok") )
```

## E0311: Effect contract mismatch in override or callback

A class method or callback violates the effect contract required by an interface method or function type.

### Failing example

```babble fail=E0311
def PureFn = interface ( def run: fn (): int )
def Bad = class () implements PureFn (
    def run = fn io (): int -> ( println("side effect"); 1 )
)
```

### Fixed example

```babble ok
def PureFn = interface ( def run: fn (): int )
def Good = class () implements PureFn (
    def run = fn (): int -> ( 1 )
)
Good().run()
```

The same code reports a callback that Java may keep and run on another thread, while the callback shares state that only one thread may use: a captured variable that is reassigned, or whose type is not `Sync`. Capture a thread-safe object instead, such as an `AtomicInteger` or a `ConcurrentHashMap`, or state `threadsafe` in the type of a function that you pass on. Java methods that only run the callback before they return, such as `Optional.map`, accept any capture (`BIP054-D10`).

### Failing example

```babble fail=E0311
def seen = list(1)
def t = java.lang.Thread(fn io () -> (seen.add(2); null))
```

### Fixed example

```babble ok
def seen = java.util.concurrent.atomic.AtomicInteger(1)
def t = java.lang.Thread(fn io () -> (seen.incrementAndGet(); null))
```

## E0312: Invalid capability annotation or conversion

A capability modifier (`unique`, `shared`, `mut`) was placed on an incompatible type or used in an invalid conversion.

### Failing example

```babble fail=E0312
def x: unique int = 1
```

### Fixed example

```babble ok
def x: int = 1
```

## E0313: Frozen or immutable value mutation

Code attempted to mutate a value that has been frozen with `freeze(...)` or typed as immutable `shared`.

### Failing example

```babble fail=E0313
def Box = class (var n: int)
def b: shared Box = freeze(Box(1))
b.n = 2
```

### Fixed example

```babble ok
def Box = class (var n: int)
def b = Box(1)
b.n = 2
b.n
```

## E0314: Unused pure expression or unthrown exception

A side-effect-free expression or constructed exception/object appears in a discarded statement position without its value being used or thrown. Either consume the value, prefix an exception with `throw`, or opt out explicitly with `discard(...)`.

### Failing example

```babble fail=E0314
def f = fn (s: string): string -> (
    s.trim()
    s
)
f(" hi ")
```

### Fixed example

```babble ok
def f = fn (s: string): string -> (
    s.trim()
)
f(" hi ")
```
