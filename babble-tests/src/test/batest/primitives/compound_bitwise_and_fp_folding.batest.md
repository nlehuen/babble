# Compound bitwise/shift assignments and IEEE-754 constant comparison folding (`BIP061`)

## Compound bitwise, shift, and floor-div assignments on int, long, and bool locals

```babble
def compound = fn (): bool -> (
    var i: int = 15
    i &= 7; i |= 16; i ^= 3; i <<= 1; i >>= 1; i >>>= 1; i //= 3
    var l: long = 31L
    l &= 15L; l |= 16L; l ^= 3L; l <<= 1; l >>= 1; l >>>= 1; l //= 3L
    var b: bool = true
    b &= true; b |= false; b ^= false
    i == 3 and l == 4L and b == true
)
assert(compound())
```

## Compound shift on int and long locals and fields with long shift count

```babble
# skip interpreter-lean: unsupported: 'int'
def C = class (var i: int, var l: long) (
    def run = fn mut (k: long): int -> (
        this.i <<= k; this.i >>= k; this.i >>>= k
        this.l <<= k; this.l >>= k; this.l >>>= k
        this.i + int(this.l)
    )
)
def shiftL = fn (k: long): int -> (var i = 16; i <<= k; i >>= k; i >>>= k; i)
assert(shiftL(2L) == 4 and C(16, 16L).run(2L) == 8)
```

## Constant float comparisons in e-graph folding (`<`, `<=`, `==`)

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: float literal
def fCmp1 = fn (x: int): bool -> (
    ((x - x) + 0.0f < 1.0f) and not (1.0f < (x - x) + 0.0f) and
        ((x - x) + 0.0f <= 0.0f) and not (1.0f <= (x - x) + 0.0f) and
        ((x - x) + 0.0f == 0.0f) and not ((x - x) + 0.0f == 1.0f)
)
def fn1: fn (int): bool = fCmp1
assert(fn1(7))
```

```diagnostic
warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:7
   |
 2 |     ((x - x) + 0.0f < 1.0f) and not (1.0f < (x - x) + 0.0f) and
   |       ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:46
   |
 2 |     ((x - x) + 0.0f < 1.0f) and not (1.0f < (x - x) + 0.0f) and
   |                                              ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:11
   |
 3 |         ((x - x) + 0.0f <= 0.0f) and not (1.0f <= (x - x) + 0.0f) and
   |           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:52
   |
 3 |         ((x - x) + 0.0f <= 0.0f) and not (1.0f <= (x - x) + 0.0f) and
   |                                                    ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:11
   |
 4 |         ((x - x) + 0.0f == 0.0f) and not ((x - x) + 0.0f == 1.0f)
   |           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:44
   |
 4 |         ((x - x) + 0.0f == 0.0f) and not ((x - x) + 0.0f == 1.0f)
   |                                            ^^^^^ both operands of '-' are identical
```

## Constant float comparisons in e-graph folding (`!=`, `>=`, `>`)

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: float literal
def fCmp2 = fn (x: int): bool -> (
    ((x - x) + 0.0f != 1.0f) and not ((x - x) + 0.0f != 0.0f) and
        (1.0f >= (x - x) + 0.0f) and not ((x - x) + 0.0f >= 1.0f) and
        (1.0f > (x - x) + 0.0f) and not ((x - x) + 0.0f > 1.0f)
)
def fn2: fn (int): bool = fCmp2
assert(fn2(7))
```

```diagnostic
warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:7
   |
 2 |     ((x - x) + 0.0f != 1.0f) and not ((x - x) + 0.0f != 0.0f) and
   |       ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:40
   |
 2 |     ((x - x) + 0.0f != 1.0f) and not ((x - x) + 0.0f != 0.0f) and
   |                                        ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:19
   |
 3 |         (1.0f >= (x - x) + 0.0f) and not ((x - x) + 0.0f >= 1.0f) and
   |                   ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:44
   |
 3 |         (1.0f >= (x - x) + 0.0f) and not ((x - x) + 0.0f >= 1.0f) and
   |                                            ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:18
   |
 4 |         (1.0f > (x - x) + 0.0f) and not ((x - x) + 0.0f > 1.0f)
   |                  ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:43
   |
 4 |         (1.0f > (x - x) + 0.0f) and not ((x - x) + 0.0f > 1.0f)
   |                                           ^^^^^ both operands of '-' are identical
```

## Constant double comparisons in e-graph folding (`<`, `<=`, `==`)

```babble
# skip babblebabble: expects front-end warnings
def dCmp1 = fn (x: int): bool -> (
    ((x - x) + 0.0 < 1.0) and not (1.0 < (x - x) + 0.0) and
        ((x - x) + 0.0 <= 0.0) and not (1.0 <= (x - x) + 0.0) and
        ((x - x) + 0.0 == 0.0) and not ((x - x) + 0.0 == 1.0)
)
def fn3: fn (int): bool = dCmp1
assert(fn3(9))
```

```diagnostic
warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:7
   |
 2 |     ((x - x) + 0.0 < 1.0) and not (1.0 < (x - x) + 0.0) and
   |       ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:43
   |
 2 |     ((x - x) + 0.0 < 1.0) and not (1.0 < (x - x) + 0.0) and
   |                                           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:11
   |
 3 |         ((x - x) + 0.0 <= 0.0) and not (1.0 <= (x - x) + 0.0) and
   |           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:49
   |
 3 |         ((x - x) + 0.0 <= 0.0) and not (1.0 <= (x - x) + 0.0) and
   |                                                 ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:11
   |
 4 |         ((x - x) + 0.0 == 0.0) and not ((x - x) + 0.0 == 1.0)
   |           ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:42
   |
 4 |         ((x - x) + 0.0 == 0.0) and not ((x - x) + 0.0 == 1.0)
   |                                          ^^^^^ both operands of '-' are identical
```

## Constant double comparisons in e-graph folding (`!=`, `>=`, `>`)

```babble
# skip babblebabble: expects front-end warnings
def dCmp2 = fn (x: int): bool -> (
    ((x - x) + 0.0 != 1.0) and not ((x - x) + 0.0 != 0.0) and
        (1.0 >= (x - x) + 0.0) and not ((x - x) + 0.0 >= 1.0) and
        (1.0 > (x - x) + 0.0) and not ((x - x) + 0.0 > 1.0)
)
def fn4: fn (int): bool = dCmp2
assert(fn4(9))
```

```diagnostic
warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:7
   |
 2 |     ((x - x) + 0.0 != 1.0) and not ((x - x) + 0.0 != 0.0) and
   |       ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:2:38
   |
 2 |     ((x - x) + 0.0 != 1.0) and not ((x - x) + 0.0 != 0.0) and
   |                                      ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:18
   |
 3 |         (1.0 >= (x - x) + 0.0) and not ((x - x) + 0.0 >= 1.0) and
   |                  ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:42
   |
 3 |         (1.0 >= (x - x) + 0.0) and not ((x - x) + 0.0 >= 1.0) and
   |                                          ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:17
   |
 4 |         (1.0 > (x - x) + 0.0) and not ((x - x) + 0.0 > 1.0)
   |                 ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:4:41
   |
 4 |         (1.0 > (x - x) + 0.0) and not ((x - x) + 0.0 > 1.0)
   |                                         ^^^^^ both operands of '-' are identical
```

## Non-negative int and long floor-div and mod with non-power-of-two positive divisor

```babble
# skip interpreter-lean: unsupported: 'long'
def nonNegDivMod = fn (): long -> (
    var s: long = 0L
    for i in 0..<10 do (s += long(i // 3 + i % 3))
    for j in 0L..<10L do (s += (j // 3L) + (j % 3L))
    s
)
assert(nonNegDivMod() == 42L)
```
