# Direct `freeze(x)` Soundness

References: `BIP053` §4.5, `BIP032`.
Adversarial soundness regressions ensuring direct `freeze(x)` on named bindings enforces every ownership, borrow-liveness, capture, parallelism, and export invariant.

```babble
# babble preamble
def Box = class (var x: int)
```

## Direct freeze of identical-binding conditional moves the binding

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (flag: bool): int -> (
    def b = Box(1)
    def fb: shared Box = freeze(if flag then (b) else (b))
    b.x = 99
    fb.x
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:5:5
   |
 5 |     b.x = 99
   |     ^
```

## Direct freeze of mixed-branch expression with named binding is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (flag: bool): int -> (
    def b = Box(1)
    def fb: shared Box = freeze(if flag then (b) else (Box(2)))
    b.x = 99
    fb.x
)
```

```diagnostic
error[E0312]: Cannot freeze expression: reaches a shared mutable value
  --> <input>:4:33
   |
 4 |     def fb: shared Box = freeze(if flag then (b) else (Box(2)))
   |                                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Direct freeze of outer variable inside parallel branch moves it and rejects concurrent use

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (): int -> (
    def b = Box(1)
    parallel (
        def fb = freeze(b)
        def v = b.x
    ) then (
        fb.x + v
    )
)
```

```diagnostic
error[E0201]: Cannot move 'b' in parallel while another branch also uses it
  --> <input>:5:18
   |
 5 |         def fb = freeze(b)
   |                  ^^^^^^^^^
```

## Disjoint direct freeze of unique bindings in parallel branches succeeds and invalidates them

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (): int -> (
    def a = Box(1)
    def b = Box(2)
    def sum = parallel (
        def fa = freeze(a)
        def fb = freeze(b)
    ) then (
        fa.x + fb.x
    )
    sum + a.x
)
```

```diagnostic
error[E0305]: Use of moved variable a
  --> <input>:11:11
   |
11 |     sum + a.x
   |           ^
```

## Direct freeze of captured outer variable inside closure is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn io (): int -> (
    def b = Box(1)
    def g = fn (): shared Box -> (freeze(b))
    def fb = g()
    b.x = 99
    fb.x
)
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:4:42
   |
 4 |     def g = fn (): shared Box -> (freeze(b))
   |                                          ^
```

## Direct freeze of nullable mut unique local holding null moves the binding

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> (
    def b: mut unique Box? = null
    def fb = freeze(b)
    discard(fb)
    if b != null then (b.x) else (0)
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:6:8
   |
 6 |     if b != null then (b.x) else (0)
   |        ^

error[E0305]: Use of moved variable b
  --> <input>:6:24
   |
 6 |     if b != null then (b.x) else (0)
   |                        ^
```

## Direct freeze of already const unique binding still moves it

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> (
    def cu = freeze(Box(1))
    def cu2 = freeze(cu)
    cu.x + cu2.x
)
```

```diagnostic
warning[W0004]: Redundant freeze(...): value is already const unique
  --> <input>:4:15
   |
 4 |     def cu2 = freeze(cu)
   |               ^^^^^^^^^^

error[E0305]: Use of moved variable cu
  --> <input>:5:5
   |
 5 |     cu.x + cu2.x
   |     ^^
```

## Direct freeze of exported top-level binding is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
export def xs: mut list of int = list(1)
def fxs = freeze(xs)
```

```diagnostic
error[E0312]: Cannot freeze xs: variable is not unique (exported definition stays visible to importers)
  --> <input>:3:18
   |
 3 | def fxs = freeze(xs)
   |                  ^^
```
