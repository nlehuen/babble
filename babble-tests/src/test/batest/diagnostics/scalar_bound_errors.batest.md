# Scalar Bound Diagnostics

Every way a Layer 2 scalar bound annotation can be invalid or empty (`BIP047-I6`, `E0239`), plus the boundary forms that stay valid: exclusion constraints, the `..<` upper bound one past the base maximum, and long literals for `long` bounds. References: `ScalarBoundParser`, `TypeAnnotations`, `DiagnosticCode.E0239`.

## Empty excluded range

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(!= 5..1) = 0
```

```diagnostic
error[E0239]: Invalid scalar bound: empty excluded range != 5..1
  --> <input>:1:12
   |
 1 | def x: int(!= 5..1) = 0
   |            ^^^^^^^
```

## Excluding every int value

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(!= -2147483648..2147483647) = 0
```

```diagnostic
error[E0239]: Empty scalar bound: != -2147483648..2147483647
  --> <input>:1:12
   |
 1 | def x: int(!= -2147483648..2147483647) = 0
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Excluding every byte value with an exclusive range

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: byte(!= -128..<128) = 1
```

```diagnostic
error[E0239]: Empty scalar bound: != -128..<128
  --> <input>:1:13
   |
 1 | def x: byte(!= -128..<128) = 1
   |             ^^^^^^^^^^^^^
```

## Less than the minimum value

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(< -2147483648) = 0
```

```diagnostic
error[E0239]: Empty scalar bound: < -2147483648
  --> <input>:1:12
   |
 1 | def x: int(< -2147483648) = 0
   |            ^^^^^^^^^^^^^
```

## Greater than the maximum value

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 2147483647) = 0
```

```diagnostic
error[E0239]: Empty scalar bound: > 2147483647
  --> <input>:1:12
   |
 1 | def x: int(> 2147483647) = 0
   |            ^^^^^^^^^^^^
```

## Reversed range constraint

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(5..1) = 3
```

```diagnostic
error[E0239]: Empty scalar bound: 5..1
  --> <input>:1:12
   |
 1 | def x: int(5..1) = 3
   |            ^^^^
```

## Disjoint constraints

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(<= 5, >= 10) = 7
```

```diagnostic
error[E0239]: Empty scalar bound: int(<= 5, >= 10)
  --> <input>:1:8
   |
 1 | def x: int(<= 5, >= 10) = 7
   |        ^^^^^^^^^^^^^^^^
```

## Character literal in an int bound

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 'a') = 1
```

```diagnostic
error[E0239]: Invalid scalar bound: character literal 'a' is not valid for int
  --> <input>:1:14
   |
 1 | def x: int(> 'a') = 1
   |              ^^^
```

## Integer literal in a char bound

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: char(> 0) = 'a'
```

```diagnostic
error[E0239]: Invalid scalar bound: char bound requires a character literal, got 0
  --> <input>:1:15
   |
 1 | def x: char(> 0) = 'a'
   |               ^
```

## Long literal in an int bound

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 5L) = 6
```

```diagnostic
error[E0239]: Invalid scalar bound: long literal 5L is not valid for int
  --> <input>:1:14
   |
 1 | def x: int(> 5L) = 6
   |              ^^
```

## Long literal overflowing long

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: long(> 99999999999999999999L) = 1L
```

```diagnostic
error[E0239]: Invalid scalar bound: literal 99999999999999999999L overflows long
  --> <input>:1:15
   |
 1 | def x: long(> 99999999999999999999L) = 1L
   |               ^^^^^^^^^^^^^^^^^^^^^
```

## Integer literal overflowing int

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(> 99999999999999999999) = 1
```

```diagnostic
error[E0239]: Invalid scalar bound: literal 99999999999999999999 overflows int
  --> <input>:1:14
   |
 1 | def x: int(> 99999999999999999999) = 1
   |              ^^^^^^^^^^^^^^^^^^^^
```

## Excluded constant is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: int(!= 0) = 0
```

```diagnostic
error[E0201]: Type error: expected int(!= 0), got int
  --> <input>:1:20
   |
 1 | def x: int(!= 0) = 0
   |        --------- expected type declared here
   |                    ^
```

## Excluded char is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x: char(!= 'a') = 'a'
```

```diagnostic
error[E0201]: Type error: expected char(!= 'a'), got char
  --> <input>:1:23
   |
 1 | def x: char(!= 'a') = 'a'
   |        ------------ expected type declared here
   |                       ^^^
```

## Boundary forms stay valid

```babble
# skip verifier-lean: Babble Core does not pass this case
# skip interpreter-lean: outside the fragment: bounded scalar types
def x: long(> 5L, != -3L) = 6L
def y: short(0..<32768) = 32767
def z: int(!= 0..<10) = 10
def w: int(!= 2147483647) = 0
assert(x + long(y) + long(z) + long(w) == 32783L)
```
