# Commutative functions that may throw

References: BIP096-D4, org.babblelang.analysis.effects.AlgebraicVerifier

A function that may throw is `commutative` when both sides also throw for the same arguments. Which of two
exceptions they raise is left open.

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
