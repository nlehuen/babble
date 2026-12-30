# Gradients of records, tuples, lists and arrays

Every case checks the reverse gradient of `f` with finite differences, the forward
derivative along `X` against the reverse one, and does both again for the gradient of `f`.

```babble
# babble preamble
def ag = import("std/autograd")
def Blk = record (w: tensor of (double, 2), s: double, o: (tensor of (double, 2))?)
def near = fn (a: double, b: double) -> ((a - b) * (a - b) < 1.0e-9)
```

```skip
babblebabble: has no tensor runtime; behaves differently at run time
lean: unsupported: tensor
```

## Record parameter

```babble
# babble large="checks both modes and the second derivative of one program"
def X = Blk((tensor of (double, 2)).of(0.5, -0.4), 1.5, null)
def f = fn (x: Blk): double -> (
    (x.w * x.s).sum().item() * x.s
)
def g = fn (x: Blk): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: Blk, b: Blk): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Present optional field of a record

```babble
# babble large="checks both modes and the second derivative of one program"
def X = Blk((tensor of (double, 2)).of(0.5, -0.4), 1.5, (tensor of (double, 2)).of(0.2, 0.9))
def f = fn (x: Blk): double -> (
    def o = x.o
    def y = if o != null then (o * x.w * o) else (x.w * x.w)
    y.sum().item() * x.s
)
def g = fn (x: Blk): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: Blk, b: Blk): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Null field of a record

```babble
# babble large="checks both modes and the second derivative of one program"
def X = Blk((tensor of (double, 2)).of(0.5, -0.4), 1.5, null)
def f = fn (x: Blk): double -> (
    def y = if x.o != null then (x.o * x.w) else (x.w * x.w)
    y.sum().item() * x.s
)
def g = fn (x: Blk): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: Blk, b: Blk): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Record built in the body

```babble
# babble large="checks both modes and the second derivative of one program"
def X = Blk((tensor of (double, 2)).of(0.5, -0.4), 1.5, (tensor of (double, 2)).of(0.2, 0.9))
def f = fn (x: Blk): double -> (
    def q = Blk(x.w * x.w, x.s * x.s, x.o)
    (q.w * q.s).sum().item() * x.s
)
def g = fn (x: Blk): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: Blk, b: Blk): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Tuple destructuring

```babble
# babble large="checks both modes and the second derivative of one program"
def X = tuple((tensor of (double, 2)).of(0.5, -0.4), 1.5)
def f = fn (x: tuple of (tensor of (double, 2), double)): double -> (
    def (w, s) = x
    (w * w * s).sum().item() * s
)
def g = fn (x: tuple of (tensor of (double, 2), double)): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: tuple of (tensor of (double, 2), double), b: tuple of (tensor of (double, 2), double)): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Tuple get

```babble
# babble large="checks both modes and the second derivative of one program"
def X = tuple((tensor of (double, 2)).of(0.5, -0.4), 1.5)
def f = fn (x: tuple of (tensor of (double, 2), double)): double -> (
    (x.get(0) * x.get(1) * x.get(1)).sum().item()
)
def g = fn (x: tuple of (tensor of (double, 2), double)): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: tuple of (tensor of (double, 2), double), b: tuple of (tensor of (double, 2), double)): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## For loop over a list

```babble
# babble large="checks both modes and the second derivative of one program"
def X = list((tensor of (double, 2)).of(0.5, -0.4), (tensor of (double, 2)).of(1.5, 0.4))
def f = fn (x: list of tensor of (double, 2)): double -> (
    var y = (tensor of (double, 2)).ones()
    for w in x do ( y = y * w * w )
    y.sum().item()
)
def g = fn (x: list of tensor of (double, 2)): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: list of tensor of (double, 2), b: list of tensor of (double, 2)): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## List get

```babble
# babble large="checks both modes and the second derivative of one program"
def X = list((tensor of (double, 2)).of(0.5, -0.4), (tensor of (double, 2)).of(1.5, 0.4))
def f = fn (x: list of tensor of (double, 2)): double -> (
    (x.get(0) * x.get(1) * x.get(1)).sum().item()
)
def g = fn (x: list of tensor of (double, 2)): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: list of tensor of (double, 2), b: list of tensor of (double, 2)): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## List built in the body

```babble
def X = 1.5
def f = fn (x: double): double -> (
    def l = list(x * x, x * x * x)
    l.at(0) * l.at(1)
)
def g = fn (x: double): double -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X) * X))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X) * X))
```

```stdout
true
true
```

## List filled in a loop

```babble
def X = 1.5
def f = fn (x: double): double -> (
    def l: mut list of double = list()
    for _ in 0..<3 do ( l.add(x * x) )
    l.at(0) * l.at(2)
)
def g = fn (x: double): double -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X) * X))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X) * X))
```

```stdout
true
true
```

## List of numbers

```babble
# babble large="checks both modes and the second derivative of one program"
def X = list(0.5, -1.5, 2.0)
def f = fn (x: list of double): double -> (
    var s = 0.0
    for v in x do ( s += v * v * v )
    s
)
def g = fn (x: list of double): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: list of double, b: list of double): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## List of tensors built in the body

```babble
# babble large="checks both modes and the second derivative of one program"
def X = (tensor of (double, 2)).of(1.5, -0.5)
def f = fn (x: tensor of (double, 2)): double -> (
    def l = list(x * 2.0, x * x)
    tensor.stack(0, l.at(0), l.at(1)).sum().item() * x.get(0)
)
def g = fn (x: tensor of (double, 2)): double -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, (ag.grad(f, X) * X).sum().item()))
println(ag.checkGrad(g, X) and near(u, (ag.grad(g, X) * X).sum().item()))
```

```stdout
true
true
```

## For loop over an array

```babble
# babble large="checks both modes and the second derivative of one program"
def X = array.of(0.5, -1.5, 2.0)
def f = fn (x: array of double): double -> (
    var s = 0.0
    for v in x do ( s += v * v * v )
    s
)
def g = fn (x: array of double): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: array of double, b: array of double): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Array at

```babble
# babble large="checks both modes and the second derivative of one program"
def X = array.of(0.5, -1.5, 2.0)
def f = fn (x: array of double): double -> (
    x.at(0) * x.at(1) * x.at(1) * x.at(2)
)
def g = fn (x: array of double): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: array of double, b: array of double): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Array read in a range loop

```babble
# babble large="checks both modes and the second derivative of one program"
def X = array.of(0.5, -1.5, 2.0)
def f = fn (x: array of double): double -> (
    var s = 1.0
    for i in 0..<x.size() do ( s *= x.at(i) )
    s
)
def g = fn (x: array of double): double -> (ag.sumSq(ag.grad(f, x)))
def dot = fn volatile (a: array of double, b: array of double): double -> (
    (ag.sumSq(ag.axpby(a, 1.0, b, 1.0)) - ag.sumSq(ag.axpby(a, 1.0, b, -1.0))) / 4.0
)
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, dot(ag.grad(f, X), X)))
println(ag.checkGrad(g, X) and near(u, dot(ag.grad(g, X), X)))
```

```stdout
true
true
```

## Array built in the body

```babble
def X = 1.5
def f = fn (x: double): double -> (
    def a = array.of(x, x * x, 2.0)
    a.at(0) * a.at(1) * a.at(2)
)
def g = fn (x: double): double -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, X)
def (_, u) = ag.jvp(g, X, X)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X) * X))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X) * X))
```

```stdout
true
true
```
