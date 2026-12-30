# Gradients through calls

Calls of functions with optional, named and captured values, and derivatives in the places where a
definition can compute one.

```babble
# babble preamble
def ag = import("std/autograd")
def sq = fn (x: double): double -> (x * x)
def plus = fn (x: double, y: double = x * x): double -> (x + y)
```

```skip
babblebabble: behaves differently at run time
interpreter-lean: stuck: No such name: import; unsupported: 'tuple'
```

## An omitted argument whose default reads another parameter

```babble
println(ag.grad(fn (x: double) -> (plus(x)), 3.0))
println(ag.jvp(fn (x: double) -> (plus(x)), 3.0, 1.0))
```

```stdout
7.0
tuple(12.0, 7.0)
```

## A differentiated function with an optional parameter

```babble
println(ag.grad(plus, 3.0))
println(ag.jvp(plus, 3.0, 1.0))
println(ag.checkGrad(plus, 3.0))
println(ag.checkpoint(plus, 3.0))
```

```stdout
7.0
tuple(12.0, 7.0)
true
12.0
```

## Named arguments in another order

```babble
def f = fn (x: double, y: double, k: double = 2.0): double -> (x - y * k)
println(ag.grad(fn (x: double) -> (f(y: x * x, x: x)), 3.0))
println(ag.jvp(fn (x: double) -> (f(k: x, y: x, x: x)), 3.0, 1.0))
```

```stdout
-11.0
tuple(-6.0, -5.0)
```

## A default that reads a captured variable

```babble
def g = fn (z: double): double -> (
    def f = fn (x: double, y: double = x * z, w: double = 1.0): double -> (x + y * w)
    f(w: z, x: z * z) + f(z)
)
println(ag.grad(g, 3.0))
println(ag.jvp(g, 3.0, 1.0))
println(ag.checkGrad(g, 3.0))
```

```stdout
121.0
tuple(102.0, 121.0)
true
```

## A tail call that omits an argument

```babble
def f = fn (n: int, x: double, s: double = x): double -> (
    if n == 0 then (s) else (f(n - 1, x * x))
)
println(ag.grad(fn (x: double) -> (f(2, x)), 3.0))
println(ag.jvp(fn (x: double) -> (f(2, x)), 3.0, 1.0))
```

```stdout
108.0
tuple(81.0, 108.0)
```

## A tail call with all arguments

```babble
def f = fn (n: int, x: double): double -> (if n == 0 then (x) else (f(n - 1, x * x)))
println(ag.grad(fn (x: double) -> (f(3, x)), 1.5))
```

```stdout
136.6875
```

## A function under another name

```babble
def f = sq
def g = fn (x: double): double -> (
    def h = f
    h(x) * x
)
println(ag.grad(f, 3.0))
println(ag.grad(g, 3.0))
```

```stdout
6.0
27.0
```

## A callback on the leaves of a tree that captures the input

```babble
def g = fn (z: double): double -> (
    def t = ag.mapLeaves(tuple(3.0, z), fn (l: double) -> (l * z))
    ag.sumSq(t) + ag.zipLeaves2(t, t, fn (a: double, b: double) -> (a * b * z)).get(0)
)
println(ag.grad(g, 3.0))
println(ag.jvp(g, 3.0, 1.0))
println(ag.checkGrad(g, 3.0))
```

```stdout
405.0
tuple(405.0, 405.0)
true
```

## Fields and defaults of a class and a record

```babble
def M = class (w: double) (
    def k = w
    def g = ag.grad(sq, w)
    def show = fn (): double -> (this.g + ag.grad(fn (x: double) -> (sq(sq(x))), this.k))
)
def R = record (w: double, s: double = ag.grad(sq, 5.0))
println(M(3.0).g)
println(M(3.0).show())
println(R(1.0))
```

```stdout
6.0
114.0
R(w: 1.0, s: 10.0)
```

## The default of a parameter

```babble
def f = fn (x: double, s: double = ag.grad(sq, 4.0)): double -> (x + s)
println(f(1.0))
```

```stdout
9.0
```

## A default method of an interface

```babble
def I = interface (
    def slope = fn (x: double): double -> (ag.grad(fn (y: double) -> (y * y), x))
)
def J = class (_a: int) implements I ()
println(J(1).slope(3.0))
```

```stdout
6.0
```

## A generic function that stops the gradient

```babble
def stop = fn of P (p: P): P -> (ag.stopGradient(p))
println(ag.grad(fn (x: double) -> (x * stop(x)), 3.0))
```

```stdout
3.0
```
