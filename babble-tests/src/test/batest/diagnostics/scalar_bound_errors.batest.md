# Scalar Bound Diagnostics

Every way a Layer 2 scalar bound annotation can be invalid or empty (`BIP047-P6`, `E0239`), plus the boundary forms that stay valid: exclusion constraints, the `..<` upper bound one past the base maximum, and long literals for `long` bounds. References: `ScalarBoundParser`, `TypeAnnotations`, `DiagnosticCode.E0239`.

## Empty excluded range

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(!= 5..1) = 0
```

```error
Invalid scalar bound: empty excluded range != 5..1
```

## Excluding every int value

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(!= -2147483648..2147483647) = 0
```

```error
Empty scalar bound: != -2147483648..2147483647
```

## Excluding every byte value with an exclusive range

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: byte(!= -128..<128) = 1
```

```error
Empty scalar bound: != -128..<128
```

## Less than the minimum value

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(< -2147483648) = 0
```

```error
Empty scalar bound: < -2147483648
```

## Greater than the maximum value

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 2147483647) = 0
```

```error
Empty scalar bound: > 2147483647
```

## Reversed range constraint

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(5..1) = 3
```

```error
Empty scalar bound: 5..1
```

## Disjoint constraints

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(<= 5, >= 10) = 7
```

```error
Empty scalar bound: int(<= 5, >= 10)
```

## Character literal in an int bound

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 'a') = 1
```

```error
Invalid scalar bound: character literal 'a' is not valid for int
```

## Integer literal in a char bound

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: char(> 0) = 'a'
```

```error
Invalid scalar bound: char bound requires a character literal, got 0
```

## Long literal in an int bound

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 5L) = 6
```

```error
Invalid scalar bound: long literal 5L is not valid for int
```

## Long literal overflowing long

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: long(> 99999999999999999999L) = 1L
```

```error
Invalid scalar bound: literal 99999999999999999999L overflows long
```

## Integer literal overflowing int

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 99999999999999999999) = 1
```

```error
Invalid scalar bound: literal 99999999999999999999 overflows int
```

## Excluded constant is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int(!= 0) = 0
```

```error
Type error: expected int(!= 0), got int
```

## Excluded char is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: char(!= 'a') = 'a'
```

```error
Type error: expected char(!= 'a'), got char
```

## Boundary forms stay valid

```babble
;; skip verifier-lean: Babble Core does not pass this case
;; skip interpreter-lean: outside the fragment: bounded scalar types
def x: long(> 5L, != -3L) = 6L
def y: short(0..<32768) = 32767
def z: int(!= 0..<10) = 10
def w: int(!= 2147483647) = 0
assert(x + long(y) + long(z) + long(w) == 32783L)
```
