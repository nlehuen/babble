# Calls of std/autograd with wrong arguments

Each call is rejected when the program is checked.

```babble
# babble preamble
def ag = import("std/autograd")
def sq = fn (x: double): double -> (x * x)
```

```skip
interpreter-lean: expects a compile-time diagnostic
```

## Spread arguments

```babble
# skip babblebabble: accepts an invalid program
def xs = list(1.0)
println(ag.zerosLike(...xs))
```

```diagnostic
error[E0246]: Autograd type error: spread arguments are not supported in std/autograd.zerosLike
  --> <input>:4:9
   |
 4 | println(ag.zerosLike(...xs))
   |         ^^^^^^^^^^^^^^^^^^^
```

## Named argument

```babble
# skip babblebabble: accepts an invalid program
println(ag.zerosLike(x: 1.0))
```

```diagnostic
error[E0220]: Unknown named parameter 'x' in zerosLike
  --> <input>:3:22
   |
 3 | println(ag.zerosLike(x: 1.0))
   |                      ^^^^^^
```

## Too few arguments

```babble
# skip babblebabble: reports a different diagnostic
println(ag.axpby(1.0, 2.0))
```

```diagnostic
error[E0220]: Wrong number of parameters for axpby: expected 4, got 2
  --> <input>:3:9
   |
 3 | println(ag.axpby(1.0, 2.0))
   |         ^^^^^^^^^^^^^^^^^^
```

## Too many arguments of checkGrad

```babble
# skip babblebabble: reports a different diagnostic
println(ag.checkGrad(sq, 1.0, 1.0e-3, 1.0e-2, 1.0e-3, 4.0))
```

```diagnostic
error[E0220]: Wrong number of parameters for checkGrad: expected 2 to 5, got 6
  --> <input>:3:9
   |
 3 | println(ag.checkGrad(sq, 1.0, 1.0e-3, 1.0e-2, 1.0e-3, 4.0))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unknown option of checkGrad

```babble
# skip babblebabble: accepts an invalid program
println(ag.checkGrad(sq, 1.0, tolerance: 0.1))
```

```diagnostic
error[E0220]: Unknown named parameter 'tolerance' in checkGrad
  --> <input>:3:31
   |
 3 | println(ag.checkGrad(sq, 1.0, tolerance: 0.1))
   |                               ^^^^^^^^^^^^^^
```

## Function with two parameters passed to one-argument grad

```babble
# skip babblebabble: reports a different diagnostic
println(ag.grad(fn (x: double, y: double): double -> (x * y))(1.0))
```

```diagnostic
error[E0246]: Autograd type error: grad expects a single-parameter function, got 2 parameter(s)
  --> <input>:3:17
   |
 3 | println(ag.grad(fn (x: double, y: double): double -> (x * y))(1.0))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Function with a missing required parameter

```babble
# skip babblebabble: accepts an invalid program
println(ag.grad(fn (x: double, y: double): double -> (x * y), 1.0))
```

```diagnostic
error[E0246]: Autograd type error: function expects 2 parameter(s), got 1
  --> <input>:3:17
   |
 3 | println(ag.grad(fn (x: double, y: double): double -> (x * y), 1.0))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Function of another type

```babble
# skip babblebabble: accepts an invalid program
println(ag.grad(fn (x: string): double -> (1.0), 1.0))
```

```diagnostic
error[E0246]: Autograd type error: function parameter 1 expects string, incompatible with double
  --> <input>:3:17
   |
 3 | println(ag.grad(fn (x: string): double -> (1.0), 1.0))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Value instead of a function

```babble
println(ag.grad(2.0, 1.0))
```

```diagnostic
error[E0246]: Autograd type error: expected function argument, got double
  --> <input>:3:17
   |
 3 | println(ag.grad(2.0, 1.0))
   |                 ^^^
```

## Integer loss

```babble
println(ag.grad(fn (x: double): int -> (1), 1.0))
```

```diagnostic
error[E0246]: Autograd type error: objective function must return a floating-point scalar or 0-D floating tensor, got int
  --> <input>:3:17
   |
 3 | println(ag.grad(fn (x: double): int -> (1), 1.0))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Vector-Jacobian product of a function that returns text

```babble
println(ag.vjp(fn (x: double): string -> ("a"), 1.0))
```

```diagnostic
error[E0246]: Autograd type error: parameter type string has no differentiable floating-point leaves
  --> <input>:3:16
   |
 3 | println(ag.vjp(fn (x: double): string -> ("a"), 1.0))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Union of two types

```babble
def x: double | string = if sq(1.0) > 0.0 then (1.0) else ("a")
println(ag.zerosLike(x))
```

```diagnostic
error[E0246]: Autograd type error: unsupported parameter tree type double | string
  --> <input>:4:22
   |
 4 | println(ag.zerosLike(x))
   |                      ^
```

## Function in a tree

```babble
println(ag.zerosLike(tuple(1.0, sq)))
```

```diagnostic
error[E0246]: Autograd type error: unsupported parameter tree type fn (x: double): double
  --> <input>:3:22
   |
 3 | println(ag.zerosLike(tuple(1.0, sq)))
   |                      ^^^^^^^^^^^^^^
```

## Recursive record

```babble
def Tree = record (value: double, left: Tree?)
println(ag.zerosLike(Tree(1.0, null)))
```

```diagnostic
error[E0246]: Autograd type error: recursive record type in parameter tree: Tree
  --> <input>:4:22
   |
 4 | println(ag.zerosLike(Tree(1.0, null)))
   |                      ^^^^^^^^^^^^^^^
```

## Trees of different types

```babble
# skip babblebabble: reports a different diagnostic
println(ag.add(1.0, tuple(1.0)))
```

```diagnostic
error[E0246]: Autograd type error: parameter tree type tuple of (double) does not match primal type double
  --> <input>:3:21
   |
 3 | println(ag.add(1.0, tuple(1.0)))
   |                     ^^^^^^^^^^
```

## customVjp whose forward function returns no pair

```babble
def f = fn (x: double): double -> (ag.customVjp(x, sq, fn (r: double, dy: double) -> (r * dy)))
println(f(1.0))
```

```diagnostic
error[E0246]: Autograd type error: customVjp forward function must return a 2-element tuple(output, residuals), got double
  --> <input>:3:52
   |
 3 | def f = fn (x: double): double -> (ag.customVjp(x, sq, fn (r: double, dy: double) -> (r * dy)))
   |                                                    ^^
```

## customVjp whose backward function returns another type

```babble
def f = fn (x: double): double -> (
    ag.customVjp(x, fn (x: double) -> (tuple(x, x)), fn (r: double, dy: double) -> ("a"))
)
println(f(1.0))
```

```diagnostic
error[E0246]: Autograd type error: customVjp backward return type string does not match primal input type double
  --> <input>:4:54
   |
 4 |     ag.customVjp(x, fn (x: double) -> (tuple(x, x)), fn (r: double, dy: double) -> ("a"))
   |                                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Leaves of different types

```babble
# skip babblebabble: reports a different diagnostic
def x = tuple(1.0, 2.0f)
println(ag.mapLeaves(x, fn (l) -> (l)))
```

```diagnostic
error[E0246]: Autograd type error: mapLeaves requires all active leaves of tuple of (double, float) to share a common scalar or tensor dtype
  --> <input>:4:22
   |
 4 | println(ag.mapLeaves(x, fn (l) -> (l)))
   |                      ^

error[E0202]: Missing type: l
  --> <input>:4:29
   |
 4 | println(ag.mapLeaves(x, fn (l) -> (l)))
   |                             ^
```

## Leaf function with too many parameters

```babble
# skip babblebabble: accepts an invalid program
println(ag.mapLeaves(1.0, fn (a: double, b: double): double -> (a)))
```

```diagnostic
error[E0246]: Autograd type error: mapLeaves callback expects 1 parameter(s), got 2
  --> <input>:3:27
   |
 3 | println(ag.mapLeaves(1.0, fn (a: double, b: double): double -> (a)))
   |                           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Leaf function that takes another type

```babble
# skip babblebabble: accepts an invalid program
println(ag.mapLeaves(1.0, fn (a: string): double -> (1.0)))
```

```diagnostic
error[E0246]: Autograd type error: leaf callback parameter 1 (string) cannot accept leaf double
  --> <input>:3:27
   |
 3 | println(ag.mapLeaves(1.0, fn (a: string): double -> (1.0)))
   |                           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Leaf function that returns another type

```babble
# skip babblebabble: accepts an invalid program
println(ag.mapLeaves(1.0, fn (a: double) -> ("a")))
```

```diagnostic
error[E0246]: Autograd type error: leaf callback return type string is incompatible with leaf double
  --> <input>:3:27
   |
 3 | println(ag.mapLeaves(1.0, fn (a: double) -> ("a")))
   |                           ^^^^^^^^^^^^^^^^^^^^^^^
```

## Tree whose type is a type parameter

```babble
# skip babblebabble: accepts an invalid program
def twice of T = fn (t: T): T -> (ag.scale(t, 2.0))
println(twice(1.0))
```

```diagnostic
error[E0246]: Autograd type error: the tree must have a concrete type, got the type parameter T
  --> <input>:3:44
   |
 3 | def twice of T = fn (t: T): T -> (ag.scale(t, 2.0))
   |                                            ^
```

## Gradient by a value whose type is a type parameter

```babble
# skip babblebabble: reports a different diagnostic
def slope of T = fn (f: fn (T): double, x: T): T -> (ag.grad(f, x))
println(slope(sq, 1.0))
```

```diagnostic
error[E0246]: Autograd type error: the tree must have a concrete type, got the type parameter T
  --> <input>:3:65
   |
 3 | def slope of T = fn (f: fn (T): double, x: T): T -> (ag.grad(f, x))
   |                                                                 ^
```

## Spread arguments of an optimizer

```babble
# skip babblebabble: accepts an invalid program
def nn = import("std/nn")
def args = list(1.0)
println(nn.globalNorm(...args))
```

```diagnostic
error[E0246]: Autograd type error: spread arguments are not supported in std/nn.globalNorm
  --> <input>:5:23
   |
 5 | println(nn.globalNorm(...args))
   |                       ^^^^^^^
```

## customVjp whose backward function takes something else

```babble
# skip babblebabble: accepts an invalid program
def f = fn (x: double) -> (
    ag.customVjp(x, fn (v: double) -> (tuple(v, v)), fn (r: string, dy: double) -> (dy))
)
println(ag.grad(f, 1.0))
```

```diagnostic
error[E0246]: Autograd type error: function parameter 1 expects string, incompatible with double
  --> <input>:4:54
   |
 4 |     ag.customVjp(x, fn (v: double) -> (tuple(v, v)), fn (r: string, dy: double) -> (dy))
   |                                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Gradient function of a function of text

```babble
println(ag.grad(fn (s: string): double -> (1.0)))
```

```diagnostic
error[E0246]: Autograd type error: parameter type string has no differentiable floating-point leaves
  --> <input>:3:17
   |
 3 | println(ag.grad(fn (s: string): double -> (1.0)))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Gradient function that returns text

```babble
println(ag.grad(fn (x: double): string -> ("a")))
```

```diagnostic
error[E0246]: Autograd type error: objective function must return a floating-point scalar or 0-D floating tensor, got string
  --> <input>:3:17
   |
 3 | println(ag.grad(fn (x: double): string -> ("a")))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Record with an unsupported field

```babble
# skip babblebabble: reports a different diagnostic
def R = record (f: fn (double): double, w: double)
println(ag.zerosLike(R(sq, 1.0)))
```

```diagnostic
error[E0246]: Autograd type error: unsupported parameter tree type fn (p0: double): double
  --> <input>:4:22
   |
 4 | println(ag.zerosLike(R(sq, 1.0)))
   |                      ^^^^^^^^^^
```

## Multi-dimensional array

```babble
def m = array of (double, 2, 2) ()
println(ag.zerosLike(m))
```

```diagnostic
error[E0246]: Autograd type error: unsupported parameter tree type array of (double, 2, 2)
  --> <input>:4:22
   |
 4 | println(ag.zerosLike(m))
   |                      ^
```

## Multi-dimensional array passed to std/nn

```babble
def nn = import("std/nn")
def m = array of (double, 2, 2) ()
println(nn.globalNorm(m))
```

```diagnostic
error[E0246]: Autograd type error: unsupported parameter tree type array of (double, 2, 2)
  --> <input>:5:23
   |
 5 | println(nn.globalNorm(m))
   |                       ^
```
