# Local e-graph constant folding of reassociated and cancelled expressions

Covers `ENodeConstFolder` binary and comparison folding when local e-graph algebraic rules combine or cancel constants at `-O1`.

## Cancellation comparisons on `int` and `long`

```babble
# skip babblebabble: reports a different diagnostic
def f = fn (x: int, y: long): int -> (
    def a = (if (x + 1) == (x + 1) then (1) else (0)) + (if (x + 1) != (x + 2) then (2) else (0))
    def b = (if (x + 1) < (x + 2) then (4) else (0)) + (if (x + 1) <= (x + 1) then (8) else (0))
    def c = (if (x + 2) > (x + 1) then (16) else (0)) + (if (x + 2) >= (x + 2) then (32) else (0))
    a + b + c
)
assert(f(5, 8L) == 63)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('x+1')
  --> <input>:2:17
   |
 2 |     def a = (if (x + 1) == (x + 1) then (1) else (0)) + (if (x + 1) != (x + 2) then (2) else (0))
   |                 ^^^^^^^^^^^^^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '<=' ('x+1')
  --> <input>:3:60
   |
 3 |     def b = (if (x + 1) < (x + 2) then (4) else (0)) + (if (x + 1) <= (x + 1) then (8) else (0))
   |                                                            ^^^^^^^^^^^^^^^^^^ both sides of '<=' are identical

warning[W0013]: Self-comparison using '>=' ('x+2')
  --> <input>:4:61
   |
 4 |     def c = (if (x + 2) > (x + 1) then (16) else (0)) + (if (x + 2) >= (x + 2) then (32) else (0))
   |                                                             ^^^^^^^^^^^^^^^^^^ both sides of '>=' are identical
```

## False cancellation comparisons and `long` comparisons

```babble
# skip babblebabble: reports a different diagnostic
def f = fn (x: int, y: long): int -> (
    def a = (if (x + 1) == (x + 2) then (1) else (0)) + (if (x + 1) != (x + 1) then (2) else (0))
    def b = (if (y + 1L) == (y + 1L) then (4) else (0)) + (if (y + 1L) != (y + 2L) then (8) else (0))
    def c = (if (y + 1L) < (y + 2L) then (16) else (0)) + (if (y + 2L) > (y + 1L) then (32) else (0))
    a + b + c
)
assert(f(5, 8L) == 60)
```

```diagnostic
warning[W0013]: Self-comparison using '!=' ('x+1')
  --> <input>:2:61
   |
 2 |     def a = (if (x + 1) == (x + 2) then (1) else (0)) + (if (x + 1) != (x + 1) then (2) else (0))
   |                                                             ^^^^^^^^^^^^^^^^^^ both sides of '!=' are identical

warning[W0013]: Self-comparison using '==' ('y+1L')
  --> <input>:3:17
   |
 3 |     def b = (if (y + 1L) == (y + 1L) then (4) else (0)) + (if (y + 1L) != (y + 2L) then (8) else (0))
   |                 ^^^^^^^^^^^^^^^^^^^^ both sides of '==' are identical
```

## Long `<=` and `>=` and reverse-ordered cancellation comparisons

```babble
# skip babblebabble: reports a different diagnostic
def f = fn (x: int, y: long): int -> (
    def a = (if (x + 2) < (x + 1) then (1) else (0)) + (if (x + 2) <= (x + 1) then (2) else (0))
    def b = (if (x + 1) > (x + 2) then (4) else (0)) + (if (x + 1) >= (x + 2) then (8) else (0))
    def c = (if (y + 1L) <= (y + 1L) then (16) else (0)) + (if (y + 2L) >= (y + 2L) then (32) else (0))
    a + b + c
)
assert(f(5, 8L) == 48)
```

```diagnostic
warning[W0013]: Self-comparison using '<=' ('y+1L')
  --> <input>:4:17
   |
 4 |     def c = (if (y + 1L) <= (y + 1L) then (16) else (0)) + (if (y + 2L) >= (y + 2L) then (32) else (0))
   |                 ^^^^^^^^^^^^^^^^^^^^ both sides of '<=' are identical

warning[W0013]: Self-comparison using '>=' ('y+2L')
  --> <input>:4:64
   |
 4 |     def c = (if (y + 1L) <= (y + 1L) then (16) else (0)) + (if (y + 2L) >= (y + 2L) then (32) else (0))
   |                                                                ^^^^^^^^^^^^^^^^^^^^ both sides of '>=' are identical
```

## Reassociated bitwise, shift, add, sub, and mul folding on `int` and `long`

```babble
def f = fn (x: int, y: long): long -> (
    def a = ((x & 7) & 3) + ((x | 4) | 2) + ((x ^ 6) ^ 3) + ((x - 1) - 2) + ((x * 2) * 3)
    def b = ((y & 7L) & 3L) + ((y | 4L) | 2L) + ((y ^ 6L) ^ 3L) + ((y - 1L) - 2L) + ((y * 2L) * 3L)
    a + b
)
assert(f(5, 5L) == 80L)
```

## Reassociated shifts and boolean XOR folding

```babble
def f = fn (x: int, y: long, b: bool): long -> (
    def a = ((x << 1) << 2) + ((x >> 1) >> 1) + ((x >>> 1) >>> 1)
    def c = ((y << 1L) << 2L) + ((y >> 1L) >> 1L) + ((y >>> 1L) >>> 1L)
    def d = if ((b ^ true) ^ false) then (1L) else (0L)
    a + c + d
)
assert(f(8, 8L, false) == 137L and f(8, 8L, true) == 136L)
```
