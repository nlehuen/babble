# Gradients through control flow and calls

Every case checks the reverse gradient of `f` with finite differences, the forward
derivative along `X` against the reverse one, and does both again for the gradient of `f`.

```babble
# babble preamble
def ag = import("std/autograd")
def math = import("std/math")
def sq = fn (x: double): double -> (x * x)
def sqt = fn (x: tensor of (double, 2)): tensor of (double, 2) -> (x * x)
def pw = fn (x: double, n: int): double -> (
    if n == 0 then (1.0) else (x * pw(x, n - 1))
)
def scale = fn (x: double, k: double = 3.0): double -> (x * k)
def near = fn (a: double, b: double) -> ((a - b) * (a - b) < 1.0e-9)
```

```skip
babblebabble: behaves differently at run time; has no tensor runtime
lean: unsupported: tensor
```

## If statement that assigns

```babble
# babble large="checks both modes and the second derivative of one program"
def X = (tensor of (double, 2)).of(1.5, -0.5)
def f = fn (x: tensor of (double, 2)): double -> (
    var y = x * x
    var n = 0
    if x.get(0) > 0.0 then ( y = y * x
    n += 1 )
    if n == 0 then ( n = 2 ) else ( y = y * 2.0 )
    y.sum().item()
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

## While loop

```babble
# babble large="checks both modes and the second derivative of one program"
def X = (tensor of (double, 2)).of(1.5, -0.5)
def f = fn (x: tensor of (double, 2)): double -> (
    var y = x
    var i = 0
    while i < 3 do ( y = y * x
    i += 1 )
    y.sum().item()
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

## While loop with a differentiated condition

```babble
def X = 1.5
def f = fn (x: double): double -> (
    var y = x
    while y < 20.0 do ( y = y * y )
    y * x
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

## For loop over a range

```babble
def X = 1.5
def f = fn (x: double): double -> (
    var y = 1.0
    for i in 0..<4 do ( y = y * x + (i as double) )
    y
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

## Nested loops

```babble
def X = 1.5
def f = fn (x: double): double -> (
    var y = x
    for _ in 0..<2 do ( for _ in 0..<2 do ( y = y * x + 0.1 ) )
    y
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

## Loop with break

```babble
def X = 1.5
def f = fn (x: double): double -> (
    var y = x
    for _ in 0..<9 do ( y = y * x
    if y > 5.0 then ( break ) )
    y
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

## Loop with continue

```babble
def X = 1.5
def f = fn (x: double): double -> (
    var y = x
    for i in 0..<4 do ( if i % 2 == 0 then ( continue )
    y = y * x )
    y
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

## Endless loop left by break

```babble
# babble large="checks both modes and the second derivative of one program"
def X = 1.5
def f = fn (x: double): double -> (
    var r = 0.0
    var i = 0
    while true do ( r += x * x
    i += 1
    if i == 3 then ( break ) )
    r * x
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

## Compound assignments

```babble
def X = 1.5
def f = fn (x: double): double -> (
    var y = x
    y += x * x
    y *= x
    y -= 1.0
    y /= x
    y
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

## Computed index

```babble
# babble large="checks both modes and the second derivative of one program"
def X = (tensor of (double, 2)).of(1.5, -0.5)
def f = fn (x: tensor of (double, 2)): double -> (
    def i = if x.get(0) > 0.0 then (1) else (0)
    x.get(i) * x.get(i) * x.get(0)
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

## Constant mask

```babble
# babble large="checks both modes and the second derivative of one program"
def X = (tensor of (double, 2)).of(1.5, -0.5)
def f = fn (x: tensor of (double, 2)): double -> (
    def m = (tensor of (bool, 2)).of(true, false)
    def z = (tensor of (double, 2)).zeros()
    tensor.where(m, x * x * x, z).sum().item()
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

## Nested calls

```babble
def X = 1.5
def f = fn (x: double): double -> (
    sq(sq(x)) * x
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

## Closure over a differentiated value

```babble
def X = 1.5
def f = fn (x: double): double -> (
    def k = x * x
    def g = fn (y: double): double -> (y * k)
    g(x) * g(k)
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

## Recursive function

```babble
def X = 1.1
def f = fn (x: double): double -> (
    pw(x, 5)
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

## Default argument

```babble
def X = 1.5
def f = fn (x: double): double -> (
    scale(x) * scale(x, k: x)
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

## Checkpointed scalar function

```babble
def X = 1.5
def f = fn (x: double): double -> (
    ag.checkpoint(sq, x) * x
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

## Checkpointed tensor function

```babble
# babble large="checks both modes and the second derivative of one program"
def X = (tensor of (double, 2)).of(1.5, -0.5)
def f = fn (x: tensor of (double, 2)): double -> (
    ag.checkpoint(sqt, x).sum().item()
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

## math.max and math.min

```babble
def X = 1.5
def f = fn (x: double): double -> (
    math.max(x * x, 1.0) * math.min(x, 9.0)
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

## Nullable tensor

```babble
# babble large="checks both modes and the second derivative of one program"
def X = (tensor of (double, 2)).of(1.5, -0.5)
def f = fn (x: tensor of (double, 2)): double -> (
    def y: (tensor of (double, 2))? = if x.get(0) > 0.0 then (x * x) else (null)
    if y != null then ((y * x).sum().item()) else (0.0)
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

## Try and catch without and with a thrown exception

```babble
def X = 1.5
def f = fn (x: double): double -> (
    def a = try (if x < 0.0 then (throw exception("e")) else (x * x * x)) catch: exception (0.0)
    def b = try (if x > 0.0 then (throw exception("e")) else (x)) catch: exception (x * x + 2.0 * x)
    a + b
)
def (_, t) = ag.jvp(f, X, X)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X) * X))
```

```stdout
true
```

## Try and finally mutating and returning differentiated locals

```babble
def X = 1.5
def f = fn (x: double): double -> (
    var s = x
    def a = try (s += x * x; s) finally (s += x)
    a * s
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

## Built-in discard over active list mutations

```babble
def X = 1.5
def f = fn (x: double): double -> (
    def ls = list(x, 1.0)
    discard(ls.set(1, x * x))
    discard(x * 5.0)
    ls.at(0) * ls.at(1)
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
