# Range and floored division effects and algebraic properties

References: `BIP031` (`range of T`, `mod`, `//`, `nothrow` / `@TERMINATING` certification, `idempotent` & division-identity algebraic verification).

## Pure, nothrow, and terminating ranges and counted loops

```babble
# skip interpreter-lean: unsupported: member step of range
def sumRange = fn nothrow (n: int): int -> (var a = 0; for i in 0..<n do (a += i); a)
def sumStep = fn nothrow (n: int): int -> (var a = 0; for i in (0..<n).step(2).reversed() do (a += i); a)
def sumStored = fn nothrow (r: range of int): int -> (var a = 0; for i in r do (a += i); a)
assert(sumRange(5) == 10 and sumStep(6) == 6 and sumStored(1..4) == 10)
```

## Nothrow constant-divisor mod/floorDiv, stepped range construction, and counted sum of squares

```babble
# skip interpreter-lean: unsupported: member step of range
def divMod = fn nothrow (x: int): int -> ( (x // 4) + (x % 4) )
def mkStep = fn nothrow (a: int, b: int): range of int -> ( (a..b).step(3).reversed() )
def sumSq = fn nothrow (n: int): int -> (
    var s = 0; for i in 1..n do ( s += i * i ); s
)
assert(divMod(-7) == -1 and mkStep(1, 10).contains(4) and sumSq(4) == 30)
```

## Variable divisor in mod violates nothrow

```babble
# skip interpreter-lean: expects a front-end error
def bad = fn nothrow (x: int, d: int): int -> ( x % d )
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:1:11
   |
 1 | def bad = fn nothrow (x: int, d: int): int -> ( x % d )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                 ----- may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or guard with 'if x != 0'
   = note: integer division may divide by zero (divisor 'd' is not proven non-zero)
```

## Variable divisor in floor division violates nothrow

```babble
# skip interpreter-lean: expects a front-end error
def bad = fn nothrow (x: int, d: int): int -> ( x // d )
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:1:11
   |
 1 | def bad = fn nothrow (x: int, d: int): int -> ( x // d )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                 ------ may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or guard with 'if x != 0'
   = note: integer division may divide by zero (divisor 'd' is not proven non-zero)
```

## Zero constant divisor in mod violates nothrow

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn nothrow (x: int): int -> ( x % 0 )
```

<!-- # QUESTIONABLE: Division/modulo by zero is misclassified as W0004 (Redundant null check or always-true type test) -->

```diagnostic
warning[W0004]: Modulo by zero: always throws java.lang.ArithmeticException
  --> <input>:1:41
   |
 1 | def bad = fn nothrow (x: int): int -> ( x % 0 )
   |                                         ^^^^^

error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:1:11
   |
 1 | def bad = fn nothrow (x: int): int -> ( x % 0 )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                         ----- may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or guard with 'if x != 0'
   = note: integer division may divide by zero (divisor '0' is not proven non-zero)
```

## Variable step on range violates nothrow

```babble
# skip interpreter-lean: expects a front-end error
def bad = fn nothrow (k: int): range of int -> ( (1..10).step(k) )
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:1:11
   |
 1 | def bad = fn nothrow (k: int): range of int -> ( (1..10).step(k) )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                  --------------- call to 'step' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'step' is not nothrow
```

## Variable step in counted for loop violates nothrow

```babble
# skip interpreter-lean: expects a front-end error
def bad = fn nothrow (k: int): int -> (
    var acc = 0
    for i in (1..10).step(k) do ( acc += i )
    acc
)
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:1:11
   |
 1 | | def bad = fn nothrow (k: int): int -> (
 2 | |     var acc = 0
 3 | |     for i in (1..10).step(k) do ( acc += i )
 4 | |     acc
 5 | | )
   | |^
 3 |     for i in (1..10).step(k) do ( acc += i )
   |              --------------- call to 'step' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'step' is not nothrow
```

## Algebraic E-graph certification for floored mod idempotence

```babble
def wrap5 = fn idempotent (x: int): int -> ( x % 5 )
def wrapNeg3 = fn idempotent (x: int): int -> ( x % -3 )
def wrap1 = fn idempotent (x: int): int -> ( x % 1 )
def bucket = fn idempotent (x: int): int -> ( x % 8 )
assert(wrap5(-7) == 3 and wrapNeg3(7) == -2 and wrap1(42) == 0 and bucket(-1) == 7)
```

## Algebraic E-graph certification for floored division identity

```babble
def reconSum = fn commutative (a: int, b: int): int -> ( (5 * (a // 5) + (a % 5)) + b )
assert(reconSum(-7, 10) == 3 and reconSum(10, -7) == 3)
```

## Floor division by 2 is not idempotent

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def bad = fn idempotent (x: int): int -> ( x // 2 )
```

```diagnostic
error[E0309]: Function bad declared idempotent violates idempotent guarantee
  --> <input>:1:11
   |
 1 | def bad = fn idempotent (x: int): int -> ( x // 2 )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Recursive seeding for floor division

```babble
def fl = fn (n: int) -> (if n <= 0 then (8) else (fl(n - 1) // 2))
def fr = fn (n: int) -> (if n <= 0 then (2) else (16 // fr(n - 1)))
assert(fl(2) == 2 and fr(1) == 8)
```

## Error propagation on left operand of //

```babble
# skip interpreter-lean: expects a front-end error
def a = missing // 2
```

```diagnostic
error[E0101]: No such name: missing
  --> <input>:1:9
   |
 1 | def a = missing // 2
   |         ^^^^^^^
```

## Range arithmetic error: number + range

```babble
# skip interpreter-lean: expects a front-end error
def bad = 1 + (2..5)
```

```diagnostic
error[E0124]: Operator +: int and range of int(2..5)
  --> <input>:1:11
   |
 1 | def bad = 1 + (2..5)
   |           ^^^^^^^^^^
```

## Range arithmetic error: range + number

```babble
# skip interpreter-lean: expects a front-end error
def bad = (1..5) + 2
```

```diagnostic
error[E0124]: Operator +: range of int(1..5) and int
  --> <input>:1:11
   |
 1 | def bad = (1..5) + 2
   |           ^^^^^^^^^^
```

## Range arithmetic error: range variable + number

```babble
# skip interpreter-lean: expects a front-end error
def r = 1..5
def bad = r + 2
```

```diagnostic
error[E0124]: Operator +: range of int(1..5) and int
  --> <input>:2:11
   |
 2 | def bad = r + 2
   |           ^^^^^
```

## Arithmetic bounds bind tighter than range operators without parentheses

```babble
# skip interpreter-lean: unsupported: 'list'
assert(list(from: 1 + 2..5 + 3) == list(3, 4, 5, 6, 7, 8))
assert(list(from: 1 + 2..<5 - 1) == list(3))
assert(list(from: 1 * 2..5 // 2) == list(2))
assert(list(from: 1 * 2..7 % 4) == list(2, 3))
```

## Range floor division error

```babble
# skip interpreter-lean: expects a front-end error
def bad = (1..5) // 2
```

```diagnostic
error[E0124]: Operator //: range of int(1..5) and int
  --> <input>:1:11
   |
 1 | def bad = (1..5) // 2
   |           ^^^^^^^^^^^
```
