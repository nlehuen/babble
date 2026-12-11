# Standard Library: std/time (`BIP051-I5`)

```skip
babblebabble: imports std/time
interpreter-lean: stuck: No such name: import
```

## Duration factories, arithmetic, and comparisons

```babble
def time = import("std/time")
def a = time.Duration.seconds(2L) + time.Duration.millis(500L)
def b = a * 2L - time.Duration.seconds(1L)
def c = b // 2L
assert(a.compareTo(b) < 0 and c == time.Duration.seconds(2L))
assert(time.Duration.ZERO.isZero())
assert((time.Duration.ZERO - a).isNegative())
print(a.inMillis(), ",", b.inSeconds(), ",", c.inMillis())
```

```stdout
2500,4,2000
```

## Instant arithmetic and comparison

```babble
def time = import("std/time")
def t0 = time.Instant(1000000000L)
def t1 = t0 + time.Duration.millis(250L)
def d = t1.since(t0)
assert(t0.compareTo(t1) < 0 and (t1 - d) == t0)
print(d.inMillis())
```

```stdout
250
```

## FakeClock deterministic test double

```babble
def time = import("std/time")
def clk = time.FakeClock(100L, 1700000000000L)
def start = clk.now()
clk.sleep(time.Duration.millis(40L))
clk.advance(time.Duration.millis(60L))
def elapsed = clk.now().since(start)
print(elapsed.inMillis(), ",", clk.epochMillis())
```

```stdout
100,1700000000100
```
