# Stack trace parity and inlined-frame reconstruction suite

References: BIP062 (logical stack-trace parity across interpret/-O0/-O1/-O2/wasm and exact -O1/-O2 [inlined] goldens)

```babble
# babble module=calc.ba
export def divide = fn (a: int, b: int): int -> (
    a // b
)
export def Math = class () static (
    def divide = fn (a: int, b: int): int -> (
        a // b
    )
)
```

## Multi-frame cross-module division by zero

```babble
# skip interpreter-lean: virtual modules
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
    while i < 1 do (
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
# skip babblebabble: reports a different diagnostic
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

```diagnostic
warning[W0017]: Variable 'cleaned' is assigned or updated, but its value is never read
  --> <input>:6:5
   |
 6 |     var cleaned = 0
   |     ^^^^^^^^^^^^^^^ modified but never read
```

```error
boom
```

```stacktrace
at inner (<input>:2)
at wrapper (<input>:8)
at <module> (<input>:13)
```

## Interface default method and class-nested lambda calling super preserve logical frames

```babble
def Greeter = interface (
    def failAt = fn (n: int): int -> (
        if n < 0 then ( recurse(n + 1) ) else ( 10 // n )
    )
)
def runThunk = fn (f: fn (): int, n: int): int -> (
    if n < 0 then ( recurse(f, n + 1) ) else ( f() )
)
def Loud = class () implements Greeter (
    def failAt = fn (n: int): int -> (
        runThunk(fn (): int -> ( super.failAt(n) ), n)
    )
)
Loud().failAt(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Greeter.failAt (<input>:3)
at failAt.<fn> (<input>:11)
at runThunk (<input>:7)
at Loud.failAt (<input>:11)
at <module> (<input>:14)
```

## Cross-module inlined static method reconstructs owner frame

```babble
# skip interpreter-lean: virtual modules
def c = import("calc.ba")
def outer = fn (n: int): int -> (
    if n < 0 then ( recurse(n + 1) ) else ( c.Math.divide(10, n) )
)
outer(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Math.divide (calc.ba:6)
at outer (<input>:3)
at <module> (<input>:5)
```

```stacktrace
# stacktrace -O1,-O2
at Math.divide (calc.ba:6) [inlined]
at outer (<input>:3)
at <module> (<input>:5)
```
