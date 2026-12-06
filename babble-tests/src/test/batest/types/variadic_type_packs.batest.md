# Variadic type packs, spread calls, and `std/func` combinators (`BIP059`)

References: `BIP059` §2–§4 (`Args...`, `tuple of (Args...)`, `args: Args...`, `f(...args)`, `BIP021` interop, `std/func` `compose`, `partial`, `memo`, `memoFix`, `Memo`, `MemoFix`).

```babble
;; babble preamble
def func = import("std/func")
def add2 = fn (a: int, b: int): int -> (a + b)
def add3 = fn (a: int, b: int, c: int): int -> (a + b + c)
def apply = fn of (Args..., R) (f: fn (Args...): R, args: Args...): R -> (f(...args))
```

## Generic pack forwarding across zero, one, and multiple arguments

```babble
def zero = fn (): int -> (42)
def one = fn (x: int): int -> (x * 2)
def fmt = fn (a: int, b: string, c: bool): string -> ("" + a + ":" + b + ":" + c)
assert(apply(zero) == 42 and apply(one, 21) == 42)
assert(apply(add2, 10, 32) == 42 and apply(fmt, 7, "ok", true) == "7:ok:true")
```

## Tuple types containing variadic packs in head and tail positions

```babble
def pack = fn of (Args...) (args: shared Args...): tuple of (Args...) -> (args)
def cons = fn of (H, Tail...) (h: shared H, tail: shared Tail...): tuple of (H, Tail...) -> (
    tuple(h, ...tail)
)
assert(pack() == tuple() and pack(1, "a") == tuple(1, "a") and cons("x", 1, 2) == tuple("x", 1, 2))
```

## Tuple types with leading pack and trailing element

```babble
def snoc = fn of (Head..., L) (hd: shared tuple of (Head...), last: shared L): tuple of (Head..., L) -> (
    tuple(...hd, last)
)
assert(snoc(tuple(1, 2), "z") == tuple(1, 2, "z") and snoc(tuple(), "z") == tuple("z"))
```

## Multiple packs concatenated in one tuple type

```babble
def concat = fn of (A..., B...) (a: shared tuple of (A...), b: shared tuple of (B...)): tuple of (A..., B...) -> (
    tuple(...a, ...b)
)
def r = concat(tuple(1, "a"), tuple(true, 2.5))
assert(r.size() == 4 and r.get(0) == 1 and r.get(1) == "a" and r.get(2) == true and r.get(3) == 2.5)
```

## Explicit variadic type pack instantiation with tuple type

```babble
def r0 = apply of (tuple of (), int) (fn (): int -> (9))
def r2 = apply of (tuple of (int, int), int) (add2, 4, 5)
assert(r0 == 9 and r2 == 9)
```

## Non-tuple type argument for variadic type parameter is rejected

```babble
apply of (int, int) (add2, 1, 2)
```

```error
Type error: variadic type parameter Args requires a tuple type argument, got int
```

## Bare variadic type parameter without ellipsis is rejected

```babble
def bad = fn of (Args...) (x: Args): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Bounded variadic type pack accepts matching elements and rejects violations

```babble
def firstInt = fn of (Ns...: int) (xs: Ns...): int -> (xs.size())
assert(firstInt() == 0 and firstInt(1, 2, 3) == 3)
```

## Bounded variadic type pack rejects non-conforming argument

```babble
def allInts = fn of (Ns...: int) (xs: Ns...): int -> (xs.size())
allInts(1, "nope")
```

```error
Type error: type argument tuple of (int, string) does not satisfy bound int
```

## Non-trailing pack rest parameter is rejected

```babble
def bad = fn of (Args...) (xs: Args..., y: int): int -> (y)
```

```error
Type error: variadic pack parameter must be trailing
```

## Spreading concrete tuple into fixed-arity function with positional and keyword-only params

```babble
def p = tuple(10, 20)
def tagged = fn (a: int, b: int, ..., tag: string = "def"): string -> (tag + ":" + (a + b))
assert(add2(...p) == 30 and add3(1, ...p) == 31 and add3(...p, 5) == 35)
assert(tagged(...p) == "def:30" and tagged(...p, tag: "sum") == "sum:30")
```

## Spreading concrete tuple into fixed-arity function with wrong arity is rejected

```babble
def p = tuple(1, 2, 3)
add2(...p)
```

```error
Too many parameters: 2 declared, 3 given
```

## BIP021 interop with optional positional and optional keyword-only parameters

```babble
def optPos = fn (a: int, b: int = 10): int -> (a + b)
def optKw = fn (a: int, ..., scale: int = 2): int -> (a * scale)
assert(apply(optPos, 5) == 15 and apply(optPos, 5, 7) == 12)
assert(apply(optKw, 6) == 12)
```

## BIP021 rejects function with required keyword-only parameter for pack parameter

```babble
def reqKw = fn (a: int, ..., scale: int): int -> (a * scale)
apply of (tuple of (int), int) (reqKw, 5)
```

```error
# error regex
.*Type error.*
```

## std/func compose works for zero, one, two, and three arguments

```babble
def zero = fn (): int -> (5)
def dbl = fn (x: int): int -> (x * 2)
def show = fn (x: int): string -> ("v=" + x)
assert(func.compose(zero, show)() == "v=5")
assert(func.compose(dbl, show)(6) == "v=12")
assert(func.compose(add2, show)(3, 4) == "v=7")
assert(func.compose(add3, show)(1, 2, 3) == "v=6")
```

## std/func partial fixes leading arguments and chains cleanly

```babble
def add10 = func.partial(add2, 10)
def add100 = func.partial(add3, 100)
def add120 = func.partial(add100, 20)
assert(add10(5) == 15 and add100(2, 3) == 105 and add120(7) == 127)
```

## std/func memo caches zero-arg, multi-arg, and nullable results

```babble
def m0 = func.memo(fn (): int -> (42))
def m2 = func.memo(add2)
def mNull = func.memo(fn (x: int): int? -> (if x == 0 then (null) else (x * 10)))
assert(m0() == 42 and m0() == 42 and m2(3, 4) == 7 and m2(3, 4) == 7)
assert(mNull(0) == null and mNull(0) == null and mNull(3) == 30)
```

## std/func memoFix computes recursive Fibonacci and multi-argument Pascal binomial

```babble
def fib = func.memoFix(fn (self: fn (int): int, n: int): int -> (
    if n <= 1 then (n) else (self(n - 1) + self(n - 2))
))
def choose = func.memoFix(fn (self: fn (int, int): int, n: int, k: int): int -> (
    if k == 0 or k == n then (1) else (self(n - 1, k - 1) + self(n - 1, k))
))
assert(fib(30) == 832040 and choose(12, 5) == 792)
```

## std/func Memo and MemoFix hermetic classes work on local mut unique instances

```babble
def runPure = fn (): int -> (
    def m = func.Memo of (tuple of (int, int), int) (add2)
    def mf = func.MemoFix of (tuple of (int), int) (
        fn (self: mut func.MemoFix of (tuple of (int), int), n: int): int -> (
            if n <= 1 then (n) else (self.apply(n - 1) + self.apply(n - 2))
        )
    )
    m.apply(3, 4) + m.apply(3, 4) + mf.apply(10)
)
assert(runPure() == 69)
```
