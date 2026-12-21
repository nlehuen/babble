# Runtime Error Diagnostics (`E06xx`)

## E0601: Integer division or modulo by zero

Integer floor division (`//`) or modulo (`mod`) was evaluated with a divisor of `0`.

### Failing example

```babble fail=E0601
def denom = 0
10 // denom
```

### Fixed example

```babble ok
def denom = 2
10 // denom
```

## E0602: Null pointer or null unwrap failure

A `null` value was unwrapped with `!` or dereferenced dynamically where a non-null object was required.

### Failing example

```babble fail=E0602
def s: string? = null
s!
```

### Fixed example

```babble ok
def s: string? = null
if s != null then ( s.length() ) else ( 0 )
```

## E0603: Index out of bounds or negative array size

An array, list, or string index was negative or greater than or equal to its length, or an array was allocated with a negative size.

### Failing example

```babble fail=E0603
def a = list(1, 2, 3)
a.get(10)
```

### Fixed example

```babble ok
def a = list(1, 2, 3)
a.get(2)
```

## E0604: Failed runtime cast or array store

A checked runtime `as` cast failed because the dynamic value was not an instance of the target type.

### Failing example

```babble fail=E0604
def x: any = "not an int"
x as int
```

### Fixed example

```babble ok
def x: any = "text"
if x is int then ( x ) else ( 0 )
```

## E0605: Assertion failed

An `assert(condition)` check evaluated to `false` at runtime.

### Failing example

```babble fail=E0605
assert(1 == 2)
```

### Fixed example

```babble ok
assert(1 + 1 == 2, "numbers must match")
```

## E0606: Uncaught thrown value

An explicit `throw` expression was not caught by any enclosing `try ... catch` block.

### Failing example

```babble fail=E0606
def Err = record (msg: string)
throw Err("boom")
```

### Fixed example

```babble ok
def Err = record (msg: string)
try ( throw Err("boom") ) catch e: Err ( e.msg )
```

## E0607: Runtime arithmetic or range error

A runtime arithmetic or range invariant was violated, such as constructing a range with step `0` or parsing an invalid integer string.

### Failing example

```babble fail=E0607
(1..10).step(0)
```

### Fixed example

```babble ok
(1..10).step(2).start()
```

## E0608: Host Java exception across interop

A host Java method or constructor invoked via Java interop threw an uncaught Java exception.

### Failing example

```babble fail=E0608
java.net.URI("http://[bad")
```

### Fixed example

```babble ok
java.net.URI("https://example.com").getHost()
```

## E0609: Dynamic module import runtime failure

A dynamic `import(expr)` failed at runtime because the target module could not be found or loaded.

### Failing example

```babble fail=E0609
def name = "missing_" + "mod.ba"
import(name)
```

### Fixed example

```babble ok
def math = import("std/math")
math.abs(-1)
```

## E0610: Stack overflow

Unbounded non-tail recursion exhausted the call stack. Rewrite self-recursive loops in tail position using `recurse(...)` for constant-stack tail-call optimization.

### Fixed example

```babble ok
def sumTo = fn (n: int, acc: int): int -> (
    if n <= 0 then ( acc ) else ( recurse(n - 1, acc + n) )
)
sumTo(1000, 0)
```

## E0611: Runtime tensor shape or dimension mismatch

A runtime tensor operation, dynamic `as tensor of (...)` narrowing, or memory-mapped view encountered a shape, rank, dtype, or element-count mismatch (`TensorShapeException`).

### Broken example

```babble fail=E0611
def d: tensor of (float, dyn) = (tensor of (float, 2)).ones()
d as tensor of (float, 3)
```

### Fixed example

```babble ok
def d: tensor of (float, dyn) = (tensor of (float, 2)).ones()
(d as tensor of (float, 2)).dim(0)
```
