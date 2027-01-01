# Miscompilations and compiler crashes found by the soak

References: `BIP032` (`BIP032-I3`, `BIP032-I4`).

Each program is the minimized form of a generated one (`-Pescape`).

## An indexed write outside an array throws in every mode

```babble
# skip interpreter-lean: unsupported: assignment to this target
def set = fn (a: mut array of int, i: int): int -> (a.at(i) = 1; a.at(0))
def add = fn (a: mut array of int, i: int): int -> (a.at(i) += 1; a.at(0))
def a = (array of int).of(5, 6)
println(set(a, 1), " ", add(a, 1))
println(try (set(a, 2)) catch ("caught"), " ", try (add(a, -1)) catch ("caught"))
```

```stdout
5 5
caught caught
```

## A constant branch that only declares a variable

```babble
if literally (true) then (def _v = 0)
def f = fn (n: int): int -> (if literally (true) then (def _v = n); n)
println(f(1), " ", f(2))
```

```stdout
1 2
```

## A function is unboxed again after later inlining

```babble
# skip interpreter-lean: unsupported: 'match'
def R = record (x: int, y: double)
def C = class (var n: int)
def f = fn (c: mut C, i: int, r: R): int -> (
    while c.n < r.x do (c.n += match i case 0 then (1) case 1..9 then (2) else (3))
    c.n
)
def g = fn (p: int): int -> (
    var s = 0
    for i in 0..<3 do (s += f(C(i), i * p, R(4, 0.5)))
    s += f(C(0), 7, R(5, 1.5))
    s + f(C(1), p, (def k = 2; R(k, 2.5)))
)
println(g(1), g(20))
```

```stdout
2223
```

## Code after an expression that always throws

```babble
# skip interpreter-lean: unsupported: 'list'
def zero = fn (): int -> (0)
def C = class (var v: int) (
    def write = fn mut (d: int): int -> (this.v = 1 // zero(); d)
)
def f = fn (c: mut C): string -> (c.write(c.v); "no")
def g = fn (n: int): int -> (
    def xs = list(n, 1)
    xs.at(0) = 2 % zero()
    xs.at(0)
)
println(try (f(C(1))) catch ("f"), try (g(1)) catch ("g"))
println(try (f(C(2))) catch ("f"), try (g(2)) catch ("g"))
```

```stdout
fg
fg
```

## Code after a block that always throws

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'list'
def h = fn (n: int): int -> (
    def xs = list(n)
    ((var v = 0; v = n); throw exception("h"))
    xs.size()
)
println(try (h(1)) catch ("caught"))
```

```diagnostic
warning[W0017]: Variable 'v' is assigned or updated, but its value is never read
  --> <input>:3:7
   |
 3 |     ((var v = 0; v = n); throw exception("h"))
   |       ^^^^^^^^^ modified but never read

warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:4:5
   |
 4 |     xs.size()
   |     ^^^^^^^^^ never executed
```

```stdout
caught
```

## A closure captures the variable of a loop that is fused

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: list of int): int -> (
    def tmp = list of int ()
    for x in xs do (tmp.add(x + 1))
    var s = 0
    for y in tmp do (
        def twice = fn (): int -> (y * 2)
        s += twice()
    )
    s
)
println(f(list(1, 2)), " ", f(list(3)))
```

```stdout
10 8
```

## A dead store inside `literally` still reads its value

```babble
def f = fn (n: int): int -> (
    var v: int? = null
    literally ((def _t = v; 0))
    v = n
    n
)
println(f(1), " ", f(2))
```

```stdout
1 2
```

## A writable field of a generic record is not frozen

```babble
def R of T = record (v: mut T)
def C = class (var v: int)
def f = fn io (n: int): string -> (
    def a = C(n)
    def b = R(a).v
    def before = b.v
    a.v = n + 1
    "" + before + " " + b.v
)
println(f(1)); println(f(5))
```

```stdout
1 2
5 6
```

## An operand of einsum that catches an error

```babble
# skip babblebabble: has no tensor runtime
# skip interpreter-lean: unsupported: type tensor
def half = fn (x: tensor of (int, 2, 3), n: int): tensor of (int, 2, 3) -> (
    tensor.einsum("ij->ij", (try (if 6 // n > 2 then (x) else (x + 1)) catch _e (x + 2)))
)
println(half(tensor.full(2), 0).get(1, 2), half(tensor.full(2), 3).get(1, 2))
```

```stdout
43
```

## The text of a literal block in an error

```babble
# skip interpreter-lean: expects a front-end error
def n = 40000
short(literally (n))
```

```error
Out of the short range: literally(n) = 40000
```

## The second derivative of a loop inside an `if`

```babble
# skip babblebabble: behaves differently at run time
# skip interpreter-lean: stuck: No such name: import
def ag = import("std/autograd")
def f = fn (x: double): double -> (
    var y = x
    if x > 0.0 then (while y < 20.0 do (y = y * y))
    y
)
def df = fn (x: double): double -> (ag.grad(f, x))
println(df(1.5), " ", ag.grad(df, 1.5))
```

```stdout
136.6875 637.875
```

## An array in parentheses becomes a tensor once

```babble
# skip babblebabble: rejects a valid program
# skip interpreter-lean: unsupported: float literal
def f = fn (n: int): float -> (
    def t: tensor of (float, dyn) = (array (n, init: 2.0f))
    t.get(n - 1)
)
println(f(4))
```

```stdout
2.0
```

## A conversion of a value that folds to a throw

```babble
# skip interpreter-lean: unsupported: 'long'
def zero = fn (): int -> (0)
def f = fn (n: int): long -> (long(n % zero()) + 1L)
def g = fn (n: int): byte -> (byte(1 // zero() + n))
println(try (f(2)) catch _e (7L), " ", try (g(2)) catch _e (byte(8)))
```

```stdout
7 8
```

## A match on a value that always throws

```babble
# skip interpreter-lean: unsupported: 'match'
var g = 3
def zero = fn (_v: int): int -> (0)
def size = fn (_p: list of int): int -> (2)
def f = fn volatile (x: int): bool -> (
    match g // zero(x) case 0 then (x > 1) case 1 then (g <= size(list(5, 6))) else (x > 2)
)
println(try (f(1)) catch _e (true))
```

```stdout
true
```

## A closure over the loop variable stays in its loop

```babble
def f = fn io (n: int) -> (
    for x in 0..<n do (if (fn () -> (x))() < 2 then (print(x, " ")))
    for x in 0..<n do (def y = x * 2; def g = fn () -> (y); print(g() + 1, " "))
)
f(3)
print("|")
```

```stdout
0 1 1 3 5 |
```

## The derivative of a function with a try copies its variables

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.ArithmeticException
# skip interpreter-lean: unsupported: non-null assertion '!'
def ag = import("std/autograd")
def f = fn (x: double, n: int): double -> (
    x * (try (6 // n) catch e: java.lang.ArithmeticException (e.getMessage()!.length()) finally (def k = n; assert(k == n)))
)
def df = fn (n: int): double -> (ag.grad(fn (x: double): double -> (f(x, n)), 1.0))
println(df(2), " ", df(0))
```

```stdout
3.0 9.0
```

## A closure can read the dimension of an enclosing function

```babble
# skip babblebabble: has no tensor runtime
# skip interpreter-lean: unsupported: type tensor
def f of (H: dim) = fn (x: tensor of (float, 4 * H)): int -> ((fn () -> ((fn () -> (H))() + H))())
def g of (H: dim) = fn (x: array of (float, H)): int -> (
    var s = 0
    for i in 0..<3 do (s += (fn (k: int) -> (H * k))(i))
    s
)
println(f((tensor of (float, 12)).zeros()), " ", g((array of float) (5)))
```

```stdout
6 15
```

## A break out of a try whose finally has its own loop

```babble
def f = fn io (n: int): int -> (
    var t = 0
    for i in 0..<n do (
        try (
            for j in 0..<n do (if j == 1 then (break); t += 10)
            if i == 1 then (continue)
            t += 100
        ) finally (while true do (t += 1; if t % 2 == 0 then (break)))
    )
    t
)
println(f(3))
```

```stdout
236
```

## An omitted argument of a slice method used as a value

```babble
# skip wasm: not portable: bound core method value
# skip interpreter-lean: unsupported: 'array'
def a = (array).of(1, 2, 3, 4)
def s = a.sliceMut(1..<4)
def fill = s.fill
def copy = s.copyTo
fill(7)
def b = (array).of(0, 0, 0)
copy(b)
println(a, " ", b)
```

```stdout
[1, 7, 7, 7] [7, 7, 7]
```

## The record assigned last is the value of a loop

```babble
def Pt = record (x: int, y: string)
def w = fn (n: int): any? -> (
    var p = Pt(0, "a")
    var i = 0
    while i < n do (i += 1; def _z = i * 2; p = Pt(p.x + i, "b"))
)
def f = fn (n: int): any? -> (
    var p = Pt(0, "a")
    for i in 0..<n do (def _z = i * 2; p = Pt(p.x + i, "c"))
)
println(w(3), " ", w(0), " ", f(3), " ", f(0))
println(w(2), " ", f(2))
```

```stdout
Pt(x: 6, y: b) null Pt(x: 3, y: c) null
Pt(x: 3, y: b) Pt(x: 1, y: c)
```
