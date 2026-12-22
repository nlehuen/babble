# Structured parallel fork-join expressions

References: `BIP043-I4` (`parallel (def ... ) [then (...)]` across front end, DRF effect checker, thread-safe interpreter, HIR, JVM `LambdaMetafactory`, and sequential Wasm 3.0 lowering).

```skip
interpreter-lean: unsupported: 'parallel'; expects a front-end error; unsupported: 'list'; unsupported: char literal
```

## Basic parallel fork-join with bindings

```babble
def sum = parallel (
    def a = 10 + 20
    def b = 3 * 4
    def c = 50 - 8
) then (
    a + b + c
)
assert(sum == 84)
```

## Parallel without then returns null

```babble
def res: any? = parallel (
    def _a = 1 + 2
    def _b = 3 + 4
)
assert(res == null)
```

## Divide-and-conquer recursion with recurse

```babble
def fib = fn (n: int): int -> (
    if n <= 1 then (n)
    else if n < 6 then (recurse(n - 1) + recurse(n - 2))
    else (
        parallel (
            def a = recurse(n - 1)
            def b = recurse(n - 2)
        ) then (a + b)
    )
)
assert(fib(10) == 55)
```

## Nested parallel fork-join blocks

```babble
def total = parallel (
    def left = parallel (
        def a = 10
        def b = 20
    ) then (a + b)
    def right = parallel (
        def c = 30
        def d = 40
    ) then (c + d)
) then (left + right)
assert(total == 100)
```

## Parallel inside class and record methods capturing this

```babble
def Calc = record (base: int) (
    def compute = fn (x: int, y: int): int -> (
        parallel (
            def a = this.base + x
            def b = this.base * y
        ) then (a + b)
    )
)
assert(Calc(10).compute(5, 3) == 45)
```

## Scoped read-only borrow of mut unique collection

```babble
def xs = list(1, 2, 3, 4)
def total = parallel (
    def s1 = xs.get(0) + xs.get(1)
    def s2 = xs.get(2) + xs.get(3)
) then (s1 + s2)
xs.add(5)
assert(total == 10 and xs.size() == 5)
```

## Disjoint move of unique collections into sibling branches

```babble
def a = list(1, 2)
def b = list(10, 20)
def total = parallel (
    def s1 = (def x = move(a); x.add(3); x.size())
    def s2 = (def y = move(b); y.add(30); y.size())
) then (s1 + s2)
assert(total == 6)
```

## Unique result returned from parallel branch stays unique

```babble
def res = parallel (
    def a = list(1, 2)
    def b = list(3, 4)
) then (
    a.add(9)
    b.add(8)
    a.size() + b.size()
)
assert(res == 6)
```

## Fail-fast exception propagation

```babble
def msg = try (
    parallel (
        def a = 1 + 2
        def b = throw exception("branch failed")
    ) then (a + b)
) catch e: exception (
    e.getMessage()
)
assert(msg == "branch failed")
```

## Sibling branches cannot see each other's bindings

```babble
# skip babblebabble: expects a front-end error
parallel (
    def a = 1
    def b = a + 1
) then (a + b)
```

```diagnostic
error[E0101]: No such name: a
  --> <input>:3:13
   |
 3 |     def b = a + 1
   |             ^
```

## Duplicate branch binding rejected

```babble
# skip babblebabble: expects a front-end error
parallel (
    def a = 1
    def a = 2
) then (a)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0102]: Duplicate parallel branch name: a
  --> <input>:3
   |
 3 |     def a = 2
   |     ^^^^^^^^^
```

## Var binding not allowed in parallel branch

```babble
# skip babblebabble: expects a front-end error
parallel (
    var a = 1
    def b = 2
) then (a + b)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0230]: var is not allowed as a parallel branch binding: use def
  --> <input>:2
   |
 2 |     var a = 1
   |     ^^^^^^^^^
```

## Return out of parallel branch rejected

```babble
# skip babblebabble: expects a front-end error
def f = fn (): int -> (
    parallel (
        def a = (return 1)
        def b = 2
    ) then (a + b)
)
f()
```

```diagnostic
error[E0201]: Cannot return out of a parallel branch
  --> <input>:3:18
   |
 3 |         def a = (return 1)
   |                  ^^^^^^^^
```

## Break out of parallel branch rejected

```babble
# skip babblebabble: expects a front-end error
while true do (
    parallel (
        def a = (break; 1)
        def b = 2
    ) then (a + b)
)
```

```diagnostic
error[E0104]: break outside of a loop
  --> <input>:3:18
   |
 3 |         def a = (break; 1)
   |                  ^^^^^
```

## Return inside nested lambda inside parallel branch allowed

```babble
def res = parallel (
    def a = (def g = fn (x: int): int -> (return x + 1); g(10))
    def b = (def h = fn (x: int): int -> (return x * 2); h(5))
) then (a + b)
assert(res == 21)
```

## Mixed bare statement and def branch with then join block

```babble
def log = fn io threadsafe (): null -> (null)
def res = parallel (
    log()
    def x = 40 + 2
) then (x)
assert(res == 42)
```

## Parallel inside class method and init constructor

```babble
def Calc = record (base: int) (
    def total: int
    init (
        this.total = parallel (
            def a = this.base + 10
            def b = this.base * 2
        ) then (def c = a + b; c)
    )
    def compute = fn (k: int): int -> (
        parallel (def x = this.base + k; def y = this.total) then (x + y)
    )
)
assert(Calc(5).compute(3) == 33)
```

## Parallel inside closure capturing outer locals and recursive self

```babble
def make = fn (n: int) -> (
    def f = fn (k: int): int -> (
        if k <= 0 then (n) else (
            parallel (
                def a = recurse(k - 1)
                def b = n + k
            ) then (a + b)
        )
    )
    f
)
assert(make(10)(2) == 33)
```

## Parallel branches containing for, try, match, nested closure, and widening

```babble
# skip babblebabble: expects front-end warnings
def k = 3
def res = parallel (
    def a: double = (var s = 0; for i in 0..<k do (s += i); s)
    def b = try (if k < 0 then (throw exception("neg")) else (match k case 1 then (1) else (k + 10))) catch _: exception (0) finally (var z = 0; z += 1)
    def c = (def g = fn (): int -> (k * 2); g())
) then (a + double(b + c))
assert(res == 22.0)
```

```diagnostic
warning[W0017]: Variable 'z' is assigned or updated, but its value is never read
  --> <input>:4:135
   |
 4 |     def b = try (if k < 0 then (throw exception("neg")) else (match k case 1 then (1) else (k + 10))) catch _: exception (0) finally (var z = 0; z += 1)
   |                                                                                                                                       ^^^^^^^^^ modified but never read
```

## Parallel join capturing branch result in closure and bare-only join

```babble
def mk = parallel (def a = 7; def b = 8) then (fn (): int -> (a + b))
assert(mk() == 15)
def noop = fn io threadsafe (): null -> (null)
assert(parallel (noop(); noop()) then (99) == 99)
```

## Parallel inside closure capturing outer binding in nested lambda

```babble
def run = fn (x: int): int -> (
    def y = x + 1
    def inner = fn (): int -> (
        parallel (
            def a = (def g = fn (): int -> (x + y); g())
            def b = parallel (def p = x; def q = y) then (p * q)
        ) then (a + b)
    )
    inner()
)
assert(run(4) == 29)
```

## Parallel inside object body and branch with match binding

```babble
def Obj = object (
    def total = parallel (
        def a = match 7 case def v if v > 5 then (v * 2) else (0)
        def b = (def s = "hi"; s.length())
    ) then (a + b)
)
assert(Obj.total == 16)
```

## Parallel inside lambda inside class method referencing this

```babble
def Box = record (v: int) (
    def make = fn (k: int) -> (
        fn (): int -> (
            parallel (
                def a = this.v + k
                def b = this.v * 2
            ) then (a + b)
        )
    )
)
assert(Box(6).make(4)() == 22)
```

## Parallel capturing forward-captured cell-boxed def

```babble
def f = fn (): int -> (
    def reader = fn (): int -> (x)
    def x = 10
    parallel (def a = x + 1; def b = reader()) then (a + b)
)
assert(f() == 21)
```

## Parallel with all primitive branch target kinds

```babble
def res = parallel (
    def b: byte = byte(2)
    def s: short = short(3)
    def c: char = 'A'
    def fl: float = float(1.5)
    def lg: long = 10L
    def flag: bool = true
) then (int(b) + int(s) + int(c) + int(fl) + int(lg) + (if flag then (1) else (0)))
assert(res == 82)
```

## Parallel branch catching exception locally

```babble
def res = parallel (
    def a = try (throw exception("local")) catch e: exception (if e.getMessage() == "local" then (5) else (0))
    def b = 10
) then (a + b)
assert(res == 15)
```

## Mixed bare statement and def branch captured by join closure

```babble
def noop = fn io threadsafe (): null -> (null)
def mk = parallel (
    noop()
    def a = 12
) then (fn (): int -> (a * 3))
assert(mk() == 36)
```

## Parallel branch using recurse as value

```babble
def rec = fn (k: int): int -> (
    if k <= 0 then (1) else (
        parallel (def a = (def g = recurse; g(k - 1)); def b = 2) then (a + b)
    )
)
assert(rec(2) == 5)
```

## Parallel branch with nameless catch, exhaustive match, and bare nested parallel

```babble
def noop = fn io threadsafe (): null -> (null)
def r = parallel (
    def a = try (throw exception("x")) catch : exception (match true case true then (2) case false then (0))
    def b = parallel (noop(); def p = 3) then (p)
) then (a + b)
assert(r == 5)
```
