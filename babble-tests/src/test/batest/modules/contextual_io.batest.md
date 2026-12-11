# Contextual `io` identifier (`BIP051-D13`)

```babble
;; babble module=io_helper.ba
export def Num = record (v: int) ()
export def make = fn (x: int): Num -> (Num(x))
```

```skip
interpreter-lean: unsupported: 'io'; virtual modules; expects a front-end error
```

## `io` as def, var, parameter, and expression identifier

```babble
def io = 41
var total = io + 1
assert(total == 42)
def addOne = fn (io: int): int -> (io + 1)
assert(addOne(io) == 42)
def f = fn io (io: int): int -> (print(io); io)
assert(f(7) == 7)
```

```stdout
7
```

## `io` as class parameter, field, module binding, and qualified type name

```babble
def io = import("io_helper.ba")
def Box = class (def io: int) (
    def get = fn (): int -> (this.io)
)
def accept = fn (x: io.Num, cb: fn (io: int): int): int -> (cb(x.v))
assert(Box(3).get() == 3)
assert(accept(io.make(10), fn (io: int): int -> (io * 2)) == 20)
```

## `io` in for, catch, match bindings, and calling clauses

```babble
;; skip babblebabble: expects front-end warnings
var s = 0
for io in 1..3 then (s += io)
assert(s == 6)
def m = match 9
    case def io if io > 5 then (io)
    else def io then (io)
assert(m == 9)
def c = try (throw exception("boom"); 0) catch io: exception then (io.getMessage()!.length())
assert(c == 4)
def apply = fn calling io (io: fn (int): int, x: int): int -> (io(x))
assert(apply(fn (n: int): int -> (n + 5), 3) == 8)
```

```stderr
Warning: Unreachable statement after diverging control flow
```

## `io` effect modifier still enforced on fn and init

```babble
;; skip babblebabble: expects a front-end error
def pureFn = fn (x: int): int -> (print(x); x)
```

```error
Function pureFn violates pure guarantee (performs I/O or external mutation): mark function as io
```
