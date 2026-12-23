# Direct `freeze(x)` Semantics and `W0004` Redundancy Warnings

References: `BIP053` §4.5, `BIP062` (structured diagnostics), `BIP066` (`W0004`).

```babble
# babble preamble
def Box = class (var v: int)
```

## Direct freeze consumes local mut unique binding and produces const unique

```babble
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (): int -> (
    def b = Box(10)
    b.v += 5
    def fb: unique Box = freeze(b)
    def sb: shared Box = fb
    sb.v
)
assert(f() == 15)
```

## Reassigning var after direct freeze restores usability without mutating frozen value

```babble
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (): int -> (
    var b = Box(1)
    def fb: shared Box = freeze(b)
    b = Box(2)
    b.v += 10
    fb.v * 100 + b.v
)
assert(f() == 112)
```

## Direct freeze inside one if branch invalidates variable after merge

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (flag: bool): int -> (
    def b = Box(1)
    if flag then (
        def fb = freeze(b)
        discard(fb)
    )
    b.v
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:8:5
   |
 8 |     b.v
   |     ^
```

## Direct freeze(move(x)) emits W0004 redundant move warning

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (): int -> (
    def b = Box(7)
    def fb = freeze(move(b))
    fb.v
)
assert(f() == 7)
```

```diagnostic
warning[W0004]: Redundant move(...) inside freeze(...): use freeze(b) directly
  --> <input>:4:21
   |
 4 |     def fb = freeze(move(b))
   |                     ^^^^^^^
```

## Indirect move inside conditional freeze succeeds without warning

```babble
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (flag: bool): int -> (
    def a = Box(1)
    def b = Box(2)
    def fb: shared Box = freeze(if flag then ( move(a) ) else ( move(b) ))
    fb.v
)
assert(f(true) == 1 and f(false) == 2)
```

## Shadowed user function named move inside freeze emits no redundant move warning

```babble
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (): int -> (
    def move = fn (n: int): mut unique Box -> ( Box(n + 1) )
    def fb = freeze(move(4))
    fb.v
)
assert(f() == 5)
```

## Freezing an already const unique value emits W0004 redundant freeze warning

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (): int -> (
    def b = Box(3)
    def cu = freeze(b)
    def cu2 = freeze(cu)
    def t = freeze(freeze(Box(4)))
    cu2.v + t.v
)
assert(f() == 7)
```

```diagnostic
warning[W0004]: Redundant freeze(...): value is already const unique
  --> <input>:5:15
   |
 5 |     def cu2 = freeze(cu)
   |               ^^^^^^^^^^

warning[W0004]: Redundant freeze(...): value is already const unique
  --> <input>:6:13
   |
 6 |     def t = freeze(freeze(Box(4)))
   |             ^^^^^^^^^^^^^^^^^^^^^^
```

## Redundant freeze(move(x)) warning is deduplicated across recursive fixpoint passes

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (n: int): int -> (
    if n <= 0 then (
        def b = Box(1)
        freeze(move(b)).v
    ) else (
        recurse(n - 1) + 1
    )
)
assert(f(2) == 3)
```

```diagnostic
warning[W0004]: Redundant move(...) inside freeze(...): use freeze(b) directly
  --> <input>:5:16
   |
 5 |         freeze(move(b)).v
   |                ^^^^^^^
```

## Move rejects double-moved deeply immutable scalar

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> (
    def n = 42
    def a = move(n)
    a + move(n)
)
```

```diagnostic
error[E0305]: Use of moved variable n
  --> <input>:5:14
   |
 5 |     a + move(n)
   |              ^
```

## Move on nullable mut unique local holding null moves the binding

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> (
    def b: mut unique Box? = null
    def c = move(b)
    discard(c)
    if b != null then (b.v) else (0)
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:6:8
   |
 6 |     if b != null then (b.v) else (0)
   |        ^

error[E0305]: Use of moved variable b
  --> <input>:6:24
   |
 6 |     if b != null then (b.v) else (0)
   |                        ^
```
