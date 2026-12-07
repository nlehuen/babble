# Stack trace parity and inlined-frame reconstruction suite

References: BIP062 (logical stack-trace parity across interpret/-O0/-O1/-O2/wasm and exact -O1/-O2 [inlined] goldens)

```babble
;; babble module=calc.ba
export def divide = fn (a: int, b: int): int -> (
    a // b
)
```

## Multi-frame cross-module division by zero

```babble
def c = import("calc.ba")
def outer = fn (n: int): int -> (
    if n < 0 then ( recurse(n + 1) ) else ( c.divide(10, n) )
)
outer(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at divide (calc.ba:2)
at outer (<input>:3)
at <module> (<input>:5)
```

## Self tail-call recursion preserves constant O(1) stack frames

```babble
def countdown = fn (n: int): int -> (
    if n == 0 then ( 10 // n ) else ( recurse(n - 1) )
)
countdown(200)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at countdown (<input>:2)
at <module> (<input>:4)
```

## Inlined helper inside caller reconstructs inlined frame at -O1 and -O2

```babble
def boom = fn (x: int): int -> (
    10 // x
)
def caller = fn (n: int): int -> (
    var res = 0
    var i = 0
    while i < 1 then (
        res = boom(n)
        i = i + 1
    )
    res
)
caller(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at boom (<input>:2)
at caller (<input>:8)
at <module> (<input>:13)
```

```stacktrace
# stacktrace -O1,-O2
at boom (<input>:2) [inlined]
at caller (<input>:8) [inlined]
at <module> (<input>:13)
```

## Exception propagating through try/finally preserves original frames

```babble
def inner = fn (x: int): int -> (
    if x == 0 then ( throw exception("boom") )
    x
)
def wrapper = fn (x: int): int -> (
    var cleaned = 0
    try (
        inner(x)
    ) finally (
        cleaned = 1
    )
)
wrapper(0)
```

```error
boom
```

```stacktrace
at inner (<input>:2)
at wrapper (<input>:8)
at <module> (<input>:13)
```
