# Module error paths: missing modules, cycles, non-string import path, export outside top level, Java packag...

References: BIP005 (modules & imports)

```babble
# babble module=mut_b.ba
def _a = import("mut_a.ba")
export def name = "b"
```

```babble
# babble module=mut_a.ba
def b = import("mut_b.ba")
export def name = "a"
export def tag = fn (): string -> ( b.name + ":" + name )
```

```babble
# babble module=cycle_b.ba
def a = import("cycle_a.ba")
export def y = "b" + a.x
```

```babble
# babble module=cycle_a.ba
def b = import("cycle_b.ba")
export def x = "a"
```

```skip
interpreter-lean: virtual modules; expects a front-end error
```

## Error: Cannot import missing.ba: no such module

```babble
# skip babblebabble: expects a front-end error
def x = import("missing.ba")
```

```diagnostic
error[E0110]: Cannot import missing.ba: no such module
  --> <input>:1:9
   |
 1 | def x = import("missing.ba")
   |         ^^^^^^^^^^^^^^^^^^^^
```

## Mutual module imports where helper reads export from non-cyclic dep chain work

```babble
def a = import("mut_a.ba")
assert(a.tag() == "b:a")
```

## Cycle reading unannotated export before definition reports cycle error

```babble
# skip babblebabble: expects a front-end error
def a = import("cycle_a.ba")
```

<!-- # QUESTIONABLE: Import cycle emits 3 cascading E0120 diagnostics with raw JSR-223 'at line number' text leaked into message -->

```diagnostic
error[E0120]: Missing type: x (import cycle with cycle_a.ba)
  --> cycle_b.ba:2:22
   |
 2 | export def y = "b" + a.x
   |                      ^^^

error[E0120]: Missing type: x (import cycle with cycle_a.ba) in cycle_b.ba at line number 2 at column number 22
  --> cycle_a.ba:1:9
   |
 1 | def b = import("cycle_b.ba")
   |         ^^^^^^^^^^^^^^^^^^^^

error[E0120]: Missing type: x (import cycle with cycle_a.ba) in cycle_b.ba at line number 2 at column number 22 in cycle_a.ba at line number 1
  --> <input>:1:9
   |
 1 | def a = import("cycle_a.ba")
   |         ^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected string, got int

```babble
# skip babblebabble: expects a front-end error
def n = import(1)
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:1:16
   |
 1 | def n = import(1)
   |                ^
```

## Error: export only applies to the top-level definitions of a file: bad

```babble
# skip babblebabble: expects a front-end error
def f = fn () -> (
    export def bad = 1
)
```

```diagnostic
error[E0111]: export only applies to the top-level definitions of a file: bad
  --> <input>:2:5
   |
 2 |     export def bad = 1
   |     ^^^^^^
```

## Java package import via import("java.util")

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: Java package import: java.util
def util = import("java.util")
def xs: mut java.util.List of string = util.ArrayList()
xs.add("hi")
assert(xs.size() == 1)
assert(xs.get(0) == "hi")
```

## Mutual recursion across cyclic modules via shared typed holder

```babble
# babble module=parity.ba
export def State = class () (
    var even: (fn volatile (n: int): bool)? = null
    var odd: (fn volatile (n: int): bool)? = null
)
export def state = State()
null
```

```babble
# babble module=even.ba
def parity = import("parity.ba")
def _odd = import("odd.ba")
export def isEven = fn volatile (n: int): bool -> (
    if n == 0 then ( true ) else (
        def f = parity.state.odd
        if f != null then ( f(n - 1) ) else ( false )
    )
)
parity.state.even = isEven
```

```babble
# babble module=odd.ba
def parity = import("parity.ba")
def _even = import("even.ba")
export def isOdd = fn volatile (n: int): bool -> (
    if n == 0 then ( false ) else (
        def f = parity.state.even
        if f != null then ( f(n - 1) ) else ( false )
    )
)
parity.state.odd = isOdd
```

```babble
def even = import("even.ba")
assert(even.isEven(10))
assert(not even.isEven(7))
```
