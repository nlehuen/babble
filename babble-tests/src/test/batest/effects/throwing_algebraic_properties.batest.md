# Commutative functions that may throw

References: BIP096-D4, org.babblelang.analysis.effects.AlgebraicVerifier

A function that may throw is `commutative` when both sides also throw for the same arguments. Which of two
exceptions they raise is left open, so guards that throw may come in either order.

## Quotients of both parameters commute

```babble
def spread = fn commutative (x: int, y: int): int -> (100 // x + 100 // y)
def f = fn (x: int, y: int): int -> (spread(x, y) - spread(y, x))
println(f(3, 7))
println(try (f(3, 0)) catch _ ("caught"))
println(try (f(0, 3)) catch _ ("caught"))
```

```stdout
0
caught
caught
```

## A helper that may throw keeps its caller commutative

```babble
def inv = fn (x: int): int -> (100 // (x - 5))
def both = fn commutative (x: int, y: int): int -> (inv(x) * inv(y))
println(both(6, 7) + both(7, 6))
```

```stdout
10000
```

## Helpers that throw text exceptions keep their caller commutative

```babble
# skip verifier-lean: outside the fragment: exception with a computed message
def positive = fn (x: int): int -> (if x <= 0 then (throw exception("not positive: " + x)) else (x))
def both = fn commutative (x: int, y: int): int -> (positive(x) + positive(y))
def f = fn (x: int, y: int): int -> (both(x, y) - both(y, x))
println(f(3, 7))
f(-1, -2)
```

```stdout
0
```

```error-any
not positive: -1
not positive: -2
```

## A guard on either parameter commutes

```babble
def add = fn commutative (x: int, y: int): int -> (
    if x < 0 or y < 0 then (throw exception("negative"))
    x + y
)
println(add(3, 4))
add(-1, 2)
```

```stdout
7
```

```error
negative
```

## Two guards in a row commute

```babble
# skip verifier-lean: outside the fragment: exception with a computed message
def add = fn commutative (x: int, y: int): int -> (
    if x < 0 then (throw exception("x is " + x))
    if y < 0 then (throw exception("y is " + y))
    x + y
)
def f = fn (x: int, y: int): int -> (add(x, y) - add(y, x))
println(f(3, 4))
f(-1, -2)
```

```stdout
0
```

```error-any
x is -1
x is -2
y is -1
y is -2
```

## Guards that throw in the other branch commute

```babble
def area = fn commutative (x: int, y: int): int -> (
    if x > 0 and y > 0 then (x * y) else (throw exception("empty"))
)
def sum = fn commutative (x: int, y: int): int -> (
    if not (x != 0 or y != 0) then (throw exception("both zero"))
    x + y
)
println(area(3, 4), sum(0, 5))
println(try (area(0, 4)) catch _ ("caught"))
sum(0, 0)
```

```stdout
125
caught
```

```error
both zero
```

## Guards that throw a record or a class commute

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
def Bad = record (at: int)
def Both = class (def x: int, def y: int) ()
def add = fn commutative (x: int, y: int): int -> (
    if x < 0 then (throw Bad(x))
    if y < 0 then (throw Bad(y))
    if x + y > 9 then (throw Both(x, y))
    x + y
)
println(add(3, 4))
println(try (add(-1, 4)) catch e: Bad (e.at))
println(try (add(5, 6)) catch e: Both (e.x * e.y))
```

```stdout
7
-1
30
```

## Guards that throw Java exceptions commute

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.IllegalArgumentException
# skip interpreter-lean: stuck: No such name: java
def add = fn commutative (x: int, y: int): int -> (
    if x < 0 or y < 0 then (throw java.lang.IllegalArgumentException("negative"))
    if x + y > 9 then (throw java.lang.IllegalStateException("sum " + (x + y), exception("cause")))
    x + y
)
println(add(3, 4))
println(try (add(5, 6)) catch e: java.lang.IllegalStateException (e.getMessage()))
```

```stdout
7
sum 11
```

## A constructor that may not terminate prevents the law

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Bad = record (at: int) (init (var i = this.at; while i != 0 do (i = i - 2)))
def add = fn commutative (x: int, y: int): int -> (
    if x < 0 or y < 0 then (throw Bad(1))
    x + y
)
```

```diagnostic
error[E0309]: Function add declared commutative violates commutative guarantee
  --> <input>:2:11
   |
 2 | | def add = fn commutative (x: int, y: int): int -> (
 3 | |     if x < 0 or y < 0 then (throw Bad(1))
 4 | |     x + y
 5 | | )
   | |^
```

## An exception argument that may not terminate prevents the law

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def spin = fn (n: int): int -> (var i = n; while i != 0 do (i = i - 2); i)
def add = fn commutative (x: int, y: int): int -> (
    if x < 0 or y < 0 then (throw exception("bad " + spin(1)))
    x + y
)
```

```diagnostic
error[E0309]: Function add declared commutative violates commutative guarantee
  --> <input>:2:11
   |
 2 | | def add = fn commutative (x: int, y: int): int -> (
 3 | |     if x < 0 or y < 0 then (throw exception("bad " + spin(1)))
 4 | |     x + y
 5 | | )
   | |^
```

## A guard on one parameter does not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def add = fn commutative (x: int, y: int): int -> (
    if x < 0 then (throw exception("negative"))
    x + y
)
```

```diagnostic
error[E0309]: Function add declared commutative violates commutative guarantee
  --> <input>:1:11
   |
 1 | | def add = fn commutative (x: int, y: int): int -> (
 2 | |     if x < 0 then (throw exception("negative"))
 3 | |     x + y
 4 | | )
   | |^
```

## A skipped condition that may throw does not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def add = fn commutative (x: int, y: int): int -> (
    if 10 // x > 9 and 10 // y > 9 then (throw exception("one"))
    x + y
)
```

```diagnostic
error[E0309]: Function add declared commutative violates commutative guarantee
  --> <input>:1:11
   |
 1 | | def add = fn commutative (x: int, y: int): int -> (
 2 | |     if 10 // x > 9 and 10 // y > 9 then (throw exception("one"))
 3 | |     x + y
 4 | | )
   | |^
```

## A guard after an early return does not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def add = fn commutative (x: int, y: int): int -> (
    if x == 0 then (return 0)
    if x < 0 or y < 0 then (throw exception("negative"))
    x * y
)
```

```diagnostic
error[E0309]: Function add declared commutative violates commutative guarantee
  --> <input>:1:11
   |
 1 | | def add = fn commutative (x: int, y: int): int -> (
 2 | |     if x == 0 then (return 0)
 3 | |     if x < 0 or y < 0 then (throw exception("negative"))
 4 | |     x * y
 5 | | )
   | |^
```

## A throwing left operand does not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def pick = fn commutative (x: int, y: int): int -> (10 // x * 0 + x * y)
```

```diagnostic
error[E0309]: Function pick declared commutative violates commutative guarantee
  --> <input>:1:12
   |
 1 | def pick = fn commutative (x: int, y: int): int -> (10 // x * 0 + x * y)
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## An unused throwing local does not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def pick = fn commutative (x: int, y: int): int -> (
    def _ = 10 // x
    x * y
)
```

```diagnostic
error[E0309]: Function pick declared commutative violates commutative guarantee
  --> <input>:1:12
   |
 1 | | def pick = fn commutative (x: int, y: int): int -> (
 2 | |     def _ = 10 // x
 3 | |     x * y
 4 | | )
   | |^
```

## Cancelled throwing terms do not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def pick = fn commutative (x: int, y: int): int -> (10 // x - 10 // x + x * y)
```

```diagnostic
error[E0309]: Function pick declared commutative violates commutative guarantee
  --> <input>:1:12
   |
 1 | def pick = fn commutative (x: int, y: int): int -> (10 // x - 10 // x + x * y)
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Casts to different types do not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def rank = fn (v: any): int -> (if v is string then (0) else (1))
def same = fn commutative (x: any, y: any): int -> (rank(x as string) + rank(y as string))
def pick = fn commutative (x: any, y: any): int -> (rank(x as string) + rank(y as java.lang.Integer))
```

```diagnostic
error[E0309]: Function pick declared commutative violates commutative guarantee
  --> <input>:3:12
   |
 3 | def pick = fn commutative (x: any, y: any): int -> (rank(x as string) + rank(y as java.lang.Integer))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A function that may not terminate does not commute

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def spin = fn (x: int): int -> (
    var i = x
    while i != 0 do (i = i - 2)
    10 // x
)
def pick = fn commutative (x: int, y: int): int -> (spin(x) + spin(y))
```

```diagnostic
error[E0309]: Function pick declared commutative violates commutative guarantee
  --> <input>:6:12
   |
 6 | def pick = fn commutative (x: int, y: int): int -> (spin(x) + spin(y))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
