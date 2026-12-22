# Leaving a try through its finally

A `return`, `break` or `continue` inside a `try` runs the `finally` block before it leaves. On
WebAssembly the try records which exit it took and dispatches on it after the `finally`, with
one dispatch arm per exit the try body can take (BIP025-D13, BIP071-D7). Every case here runs on
WebAssembly too.

References: BIP025-D13, BIP071-D7

## return runs the finally block first

```babble
var log = 0
def f = fn io (n: int): int -> (
    try (
        if n > 0 then (return n * 2)
        -1
    ) finally (
        log += 1
    )
)
assert(f(3) == 6)
assert(f(0) == -1)
assert(log == 2)
```

## continue runs the finally block of each skipped iteration

```babble
var log = 0
var sum = 0
for i in 0 ..< 5 do (
    try (
        if i % 2 == 0 then (continue)
        sum += i
    ) finally (
        log += 1
    )
)
assert(sum == 4)
assert(log == 5)
```

## A finally that throws after a break leaves no stale exit behind

At `j == 1` the inner loop breaks and its `finally` throws, so the break never completes. The
next time the try runs, it must complete normally and not repeat that break.

```babble
# skip babblebabble: expects front-end warnings
# skip verifier-lean: outside the fragment: typed catch
var log = 0
var runs = 0
for j in 1 ..< 4 do (
    try (
        for _ in 1 ..< 4 do (
            try (
                if j == 1 then (break)
                runs += 1
            ) finally (
                log += 1
                if j == 1 then (throw exception("boom"))
            )
        )
    ) catch _: exception (log += 100)
)
assert(runs == 6 and log == 107)
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:11:33
   |
11 |                 if j == 1 then (throw exception("boom"))
   |                                 ^^^^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## return leaves a loop through two nested finally blocks

```babble
var log = 0
def g = fn io (): int -> (
    var i = 0
    while true do (
        i += 1
        try (
            try (
                if i == 3 then (return i)
            ) finally (
                log += 1
            )
        ) finally (
            log += 10
        )
    )
    0
)
assert(g() == 3)
assert(log == 33)
```

## continue and a value break pass through nested finally blocks

```babble
var log = 0
def h = fn io (): int? -> (
    var i = 0
    while i < 10 do (
        i += 1
        try (
            try (
                if i < 3 then (continue)
                if i == 5 then (break i * 7)
            ) finally (
                log += 1
            )
        ) finally (
            log += 10
        )
    )
)
assert(h() == 35)
assert(log == 55)
```

## A break in a for loop's iterable leaves the enclosing loop

The iterable is evaluated before the `for` loop starts, so its `break` targets the `while`.

```babble
# skip verifier-lean: outside the fragment: for over a non-range
var log = 0
var n = 0
while n < 5 do (
    n += 1
    try (
        for _ in (if n == 2 then (break) else (0 ..< 2)) do (
            log += 1
        )
    ) finally (
        log += 100
    )
)
assert(n == 2)
assert(log == 202)
```
