# While loops: zero/N iterations, nested loops, nullable return, any truthiness, and loop-local closure capture

References: TypeChecker, Interpreter, HirBuilder

## Case 1

```babble
var total = 0
var i = 1
while i <= 4 do (
    var j = 1
    while j <= i do (
        total += j
        j += 1
    )
    i += 1
)
assert(total == 20)
```

## Case 2

```babble
# skip interpreter-lean: stuck: No such name: classof
var x = 0
def r = while x > 0 do (
    x -= 1
    x
)
assert(r == null)
assert(classof(r) == null)
```

## Case 3

```babble
var i = 0
def r = while i < 3 do (
    i += 1
    i * 10
)
assert(r == 30)
```

## Truthy condition of type any stops when value becomes 0

```babble
# skip verifier-lean: Featherweight stuck on a condition that is not a boolean
def asAny = fn (v: int): any -> ( v )
var n = 3
var sum = 0
while asAny(n) do (
    sum += n
    n -= 1
)
assert(sum == 6)
assert(n == 0)
```

## Case 5

```babble
var i = 0
var lastFn: fn (): int = fn () -> ( 0 )
while i < 3 do (
    def snap = i * 2
    lastFn = fn (): int -> ( snap )
    i += 1
)
assert(lastFn() == 4)
```
