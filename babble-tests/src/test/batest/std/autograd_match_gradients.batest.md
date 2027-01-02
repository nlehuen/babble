# Gradients through pattern matching

Every case checks the reverse gradient of `f` with finite differences and the forward derivative
against the reverse one.

```babble
# babble preamble
def ag = import("std/autograd")
def Circle = record (r: double)
def Box = record (w: double, h: double, inner: Circle?)
```

```skip
babblebabble: behaves differently at run time
interpreter-lean: unsupported: 'match'
```

## A record pattern

```babble
def f = fn (b: Box): double -> (
    match b
        case is Box(def w, def h, null) then (w * h)
        case is Box(def w, _, is Circle(def r)) then (w * r * r)
)
def b = Box(2.0, 3.0, Circle(5.0))
println(ag.grad(f, Box(2.0, 3.0, null)))
println(ag.grad(f, b))
println(ag.checkGrad(f, b))
println(ag.jvp(f, b, b))
```

```stdout
Box(w: 3.0, h: 2.0, inner: null)
Box(w: 25.0, h: 0.0, inner: Circle(r: 20.0))
true
tuple(50.0, 150.0)
```

## A type pattern that binds

```babble
def area = fn (s: Circle | Box): double -> (
    match s
        case def c: Circle then (c.r * c.r)
        case def b: Box then (b.w * b.h)
)
def f = fn (x: double): double -> (area(Circle(x)) * area(Box(x, 2.0, null)))
println(ag.grad(f, 3.0))
println(ag.jvp(f, 3.0, 1.0))
println(ag.checkGrad(f, 3.0))
```

```stdout
54.0
tuple(54.0, 54.0)
true
```

## A tuple pattern with a guard

```babble
def f = fn (t: tuple of (double, double)): double -> (
    match t
        case is tuple(def a, def b) if a > b then (a * a * b)
        case is tuple(def a, def b) then (a * b * b)
)
println(ag.grad(f, tuple(3.0, 2.0)))
println(ag.grad(f, tuple(2.0, 3.0)))
println(ag.jvp(f, tuple(2.0, 3.0), tuple(1.0, 1.0)))
```

```stdout
tuple(12.0, 9.0)
tuple(9.0, 12.0)
tuple(18.0, 21.0)
```

## A nested tuple pattern

```babble
def f = fn (t: tuple of (double, tuple of (double, double))): double -> (
    match t
        case is tuple(def a, is tuple(def b, def c)) then (a * b * c)
)
println(ag.grad(f, tuple(2.0, tuple(3.0, 5.0))))
println(ag.jvp(f, tuple(2.0, tuple(3.0, 5.0)), tuple(1.0, tuple(1.0, 0.0))))
```

```stdout
tuple(15.0, tuple(10.0, 6.0))
tuple(30.0, 25.0)
```

## A match on a number with an else variable

```babble
def f = fn (x: double): double -> (
    match x * 2.0
        case 4.0 then (x)
        case < 0.0 then (-x)
        else def y (y * y)
)
println(ag.grad(f, 2.0))
println(ag.grad(f, -1.0))
println(ag.grad(f, 3.0))
println(ag.jvp(f, 3.0, 1.0))
```

```stdout
1.0
-1.0
24.0
tuple(36.0, 24.0)
```

## A match on a constant

```babble
def f = fn (x: double, k: int): double -> (
    match k
        case 0 or 1 then (x)
        case in 2..5 then (x * x)
        else (x * x * x)
)
def g = fn (x: double): double -> (f(x, 1) + f(x, 3) * f(x, 9))
println(ag.grad(g, 2.0))
println(ag.jvp(g, 2.0, 1.0))
```

```stdout
81.0
tuple(34.0, 81.0)
```

## A match in a loop

```babble
def f = fn (x: double): double -> (
    var y = x
    for i in 0..4 do (
        match i % 3
            case 0 then (y = y * x)
            case 1 then (y += x)
            else (y = y * y)
    )
    y
)
println(ag.checkGrad(f, 1.1))
```

```stdout
true
```

## A nullable value

```babble
def f = fn (x: double): double -> (
    def c = if x > 1.0 then (Circle(x * x)) else (null)
    match c
        case null then (x)
        case is Circle(def r) then (r * x)
)
println(ag.grad(f, 2.0))
println(ag.grad(f, 0.5))
```

```stdout
12.0
1.0
```

## A list pattern

```babble
def f = fn (xs: list of double): double -> (
    match xs
        case is list(def a, def b) then (a * b)
        else (xs.get(0))
)
println(ag.grad(f, list(2.0, 3.0)))
println(ag.jvp(f, list(2.0, 3.0), list(1.0, 0.0)))
```

```stdout
[3.0, 2.0]
tuple(6.0, 3.0)
```

## An array pattern

```babble
def f = fn (xs: array of double): double -> (
    match xs
        case is array(def a, def b) then (a * a * b)
        else (0.0)
)
println(ag.grad(f, (array of double).of(2.0, 3.0)).at(0))
println(ag.jvp(f, (array of double).of(2.0, 3.0), (array of double).of(1.0, 1.0)))
```

```stdout
12.0
tuple(12.0, 16.0)
```

## The forward derivative of a value of one of two record types

```babble
def f = fn (x: double): double -> (
    def s: Circle | Box = if x > 1.0 then (Circle(x)) else (Box(x, 2.0, null))
    match s
        case def c: Circle then (c.r * c.r)
        case def b: Box then (b.w * b.h)
)
println(ag.jvp(f, 3.0, 1.0))
println(ag.jvp(f, 0.5, 1.0))
```

```stdout
tuple(9.0, 6.0)
tuple(1.0, 2.0)
```

## A tuple pattern with a rest binding

```babble
def f = fn (t: tuple of (double, double, double)): double -> (
    match t
        case is tuple(def a, ...def tail) then (a * tail.get(0) + tail.get(1) * tail.get(1))
)
def x0 = tuple(2.0, 3.0, 4.0)
println(ag.grad(f, x0))
println(ag.jvp(f, x0, tuple(1.0, 1.0, 1.0)))
println(ag.checkGrad(f, x0))
```

```stdout
tuple(3.0, 2.0, 8.0)
tuple(22.0, 13.0)
true
```

## A list pattern with a rest binding

```babble
def f = fn (xs: list of double): double -> (
    match xs
        case is list(def h, ...def tl) if tl.size() == 2 then (h * tl.at(0) + tl.at(1) * tl.at(1))
        else (0.0)
)
def x0 = list(2.0, 3.0, 4.0)
println(ag.grad(f, x0))
println(ag.jvp(f, x0, list(1.0, 1.0, 1.0)))
println(ag.checkGrad(f, x0))
```

```stdout
[3.0, 2.0, 8.0]
tuple(22.0, 13.0)
true
```

## An array pattern with a rest binding

```babble
def f = fn (xs: array of double): double -> (
    match xs
        case is array(def h, ...def tl) if tl.size() == 2 then (h * tl.at(0) + tl.at(1) * tl.at(1))
        else (0.0)
)
def x0 = (array of double).of(2.0, 3.0, 4.0)
def g = ag.grad(f, x0)
println(tuple(g.at(0), g.at(1), g.at(2)))
println(ag.jvp(f, x0, (array of double).of(1.0, 1.0, 1.0)))
println(ag.checkGrad(f, x0))
```

```stdout
tuple(3.0, 2.0, 8.0)
tuple(22.0, 13.0)
true
```
