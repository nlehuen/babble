# Booleans, short-circuit and/or, not, truthiness, same(), and assert/suppose

References: BIP011 (core scalar types), BIP008 (strict bool in assert), Values.same

## Case 1

```babble
var calls = 0
def bump = fn io (r: bool): bool -> ( calls += 1; r )
assert(not (false and bump(true)))
assert(calls == 0)
assert(true or bump(true))
assert(calls == 0)
assert(true and bump(true))
assert(calls == 1)
assert(not (false or bump(false)))
assert(calls == 2)
```

## Only null, false, 0, 0.0 are falsy; "" is truthy (not binds below ==)

```babble
# skip verifier-lean: outside the fragment: a condition on null
assert((not true) == false)
assert(not false)
assert(not null)
assert(not 0)
assert((not 1) == false)
assert((not "") == false)
assert((not "a") == false)
assert(not 0.0)
assert((not 0.5) == false)
```

## Case 3

```babble
# skip interpreter-lean: stuck: No such name: same
def anyOf = fn (v: any?): any? -> (v)
assert(true == true)
assert(not (anyOf(true) == 1))
assert(not (anyOf(false) == null))
assert(null == null)
assert(anyOf(null) != 1)
def a = "ab"
def b = "a" + "b"
assert(a == b)
assert(same(null, null))
# same() uses value equality for numbers, booleans, and strings
assert(same(1, 1.0))
```

## Truthiness with any? values in if: only null, false, 0, 0.0 are falsy; "" is truthy

```babble
# skip verifier-lean: Featherweight stuck on a condition that is not a boolean
def dyn = fn (v: any?): any? -> ( v )
def truthy = fn (v: any?): bool -> ( if v then ( true ) else ( false ) )
assert(not truthy(dyn(null)))
assert(not truthy(dyn(false)))
assert(truthy(dyn(true)))
assert(not truthy(dyn(0)))
assert(truthy(dyn(2)))
assert(not truthy(dyn(0.0)))
assert(truthy(dyn(0.1)))
assert(truthy(dyn("")))
assert(truthy(dyn("hi")))
```

## Truthiness of unboxed nullable scalars (`int?`, `bool?`, `double?`)

```babble
# skip verifier-lean: Featherweight stuck on a condition that is not a boolean
def truthyOpt = fn (xi: int?, xb: bool?, xd: double?): int -> (
    (if xi then (1) else (0)) + (if xb then (10) else (0)) + (if xd then (100) else (0))
)
assert(truthyOpt(null, null, null) == 0)
assert(truthyOpt(0, false, 0.0) == 0)
assert(truthyOpt(7, true, 0.25) == 111)
```

## Error: Assertion failed: 1==2

```babble
assert(1 == 2)
```

```error
Assertion failed: 1==2
```

## Error: custom suppose

```babble
# skip interpreter-lean: stuck: No such name: suppose
suppose(1 == 2, "custom suppose")
```

```error
custom suppose
```

## Error: Type error: expected bool, got int

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
assert(1)
```

```diagnostic
error[E0201]: Type error: expected bool, got int
  --> <input>:1:8
   |
 1 | assert(1)
   |        ^
```

## Error: Type error: expected bool, got any

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def dyn = fn (v: any): any -> ( v )
assert(dyn(1))
```

```diagnostic
error[E0201]: Type error: expected bool, got any
  --> <input>:2:8
   |
 2 | assert(dyn(1))
   |        ^^^^^^
```

## Branch-merged boolean equality and inequality

```babble
def cmpBool = fn (p: bool): bool -> (
    def a = if p then (true) else (true)
    def b = if p then (false) else (false)
    (a == a) and not (a == b) and (a != b) and not (b != b)
)
var f = cmpBool
assert(f(true) and f(false))
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:2:13
   |
 2 |     def a = if p then (true) else (true)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code

warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:3:13
   |
 3 |     def b = if p then (false) else (false)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code

warning[W0013]: Self-comparison using '==' ('a')
  --> <input>:4:6
   |
 4 |     (a == a) and not (a == b) and (a != b) and not (b != b)
   |      ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '!=' ('b')
  --> <input>:4:53
   |
 4 |     (a == a) and not (a == b) and (a != b) and not (b != b)
   |                                                     ^^^^^^ both sides of '!=' are identical
```

## Branch-merged nullable equality and inequality

```babble
# skip verifier-lean: outside the fragment: comparison with null
def cmpNull = fn (p: bool, n: string?, s: string?): bool -> (
    def a: string? = if p then (n) else (null)
    def b: string? = if p then (s) else ("ok")
    def aEq = (a == null); def aNe = (a != null)
    def bNe = (b != null); def bEq = (b == null)
    aEq and not aNe and bNe and not bEq and (a != b)
)
var f = cmpNull
assert(f(true, null, "ok") and f(false, null, "ok"))
```
