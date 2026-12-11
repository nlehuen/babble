# Variadic type packs, spread calls, and `std/func` combinators (`BIP059`)

References: `BIP059` §2–§4 (`Args...`, `tuple of (Args...)`, `args: Args...`, `f(...args)`, `BIP021` interop, `std/func` `compose`, `partial`, `memo`, `memoFix`, `Memo`, `MemoFix`).

```babble
;; babble preamble
def func = import("std/func")
def add2 = fn (a: int, b: int): int -> (a + b)
def add3 = fn (a: int, b: int, c: int): int -> (a + b + c)
def apply = fn of (Args..., R) (f: fn (Args...): R, args: Args...): R -> (f(...args))
```

```skip
interpreter-lean: expects a front-end error; unsupported: variadic parameters; regex expectation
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
;; skip babblebabble: expects a front-end error
apply of (int, int) (add2, 1, 2)
```

```error
Type error: variadic type parameter Args requires a tuple type argument, got int
```

## Bare variadic type parameter without ellipsis is rejected

```babble
;; skip babblebabble: expects a front-end error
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
;; skip babblebabble: expects a front-end error
def allInts = fn of (Ns...: int) (xs: Ns...): int -> (xs.size())
allInts(1, "nope")
```

```error
Type error: type argument tuple of (int, string) does not satisfy bound int
```

## Non-trailing pack rest parameter is rejected

```babble
;; skip babblebabble: expects a front-end error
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
;; skip babblebabble: expects a front-end error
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
;; skip babblebabble: expects a front-end error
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

## Pack-to-pack forwarding with fixed prefix and nested combinators

```babble
def addPrefix = fn of (A, Rest..., R) (
    f: fn (A, Rest...): R, a: shared A
): fn (Rest...): R -> (
    fn (rest: Rest...): R -> (f(a, ...rest))
)
def wrapMemo = fn of (A, Rest..., R) (
    f: shared fn (A, Rest...): shared R
): fn (shared A, shared Rest...): shared R -> (func.memo(f))
assert(addPrefix(add3, 10)(2, 3) == 15 and wrapMemo(add3)(1, 2, 3) == 6)
```

## Pack callback passed to fixed-arity consumer and bounded pack forwarding

```babble
def accept2 = fn (f: fn (int, int): int): int -> (f(3, 4))
def polySum = fn of (Xs...: int) (xs: Xs...): int -> (
    var s = 0
    for x in xs then (s += x)
    s
)
def fwd = fn of (Ns...: int) (xs: shared Ns...): int -> (polySum(...xs))
assert(accept2(polySum of (tuple of (int, int))) == 7 and fwd(1, 2, 3) == 6)
```

## Bounded comparable pack supports tuple comparison inside generic function

```babble
def cmpPacks = fn of (Ks...: int) (
    a: tuple of (Ks...), b: tuple of (Ks...)
): bool -> (a < b)
assert(cmpPacks(tuple(1, 2), tuple(1, 3)) and not cmpPacks(tuple(2, 1), tuple(1, 3)))
```

## Fixed prefix get and dynamic get on tuple with pack tail

```babble
def headAndGet = fn of (Rest...) (t: tuple of (int, Rest...), idx: int): int -> (
    def h: int = t.get(0)
    def dyn = t.get(idx)
    h + (if dyn is int then (dyn) else (0))
)
assert(headAndGet(tuple(10, 5, "x"), 1) == 15 and headAndGet(tuple(10, "x"), 1) == 10)
```

## Spreading concrete tuple into generic function and optional parameters

```babble
def pair = tuple(10, 20)
def idPair = fn of (A, B) (a: shared A, b: shared B): tuple of (A, B) -> (tuple(a, b))
def withOpt = fn (a: int, b: int, c: int = 5): int -> (a + b + c)
assert(idPair(...pair) == tuple(10, 20) and withOpt(...pair) == 35 and withOpt(...pair, 1) == 31)
```

## Homogeneous rest function passed to explicitly pinned pack consumer

```babble
def sumAll = fn (xs: int...): int -> (
    var s = 0
    for x in xs then (s += x)
    s
)
assert(apply of (tuple of (int, int, int), int) (sumAll, 1, 2, 3) == 6)
assert(apply of (tuple of (), int) (sumAll) == 0)
```

## Unpinned homogeneous rest function cannot infer variadic pack

```babble
;; skip babblebabble: expects a front-end error
def sumAll = fn (xs: int...): int -> (var c = 0; for x in xs then (c += 1); c)
apply(sumAll, 1, 2)
```

```error
Missing type: cannot infer type arguments for apply
```

## Spread argument after named argument is rejected

```babble
;; skip babblebabble: expects a front-end error
def p = tuple(1, 2)
add2(b: 3, ...p)
```

```error
Missing parameter: a
```

## Spreading variadic pack into fixed-arity function is rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (args: Args...): int -> (add2(...args))
```

```error
# error regex
.*Cannot spread.*|.*Type error.*|.*variadic.*
```

## Spreading non-tuple into pack rest parameter is rejected

```babble
;; skip babblebabble: expects a front-end error
apply(add2, ...list(1, 2))
```

```error
# error regex
.*Type error.*|.*expected tuple.*|.*Cannot spread.*
```

## Spreading tuple with unknown named argument is rejected

```babble
;; skip babblebabble: expects a front-end error
def p = tuple(1, 2)
add2(...p, nope: 3)
```

```error
No such parameter: nope
```

## Spreading tuple with duplicate named argument is rejected

```babble
;; skip babblebabble: expects a front-end error
def tagged = fn (a: int, ..., tag: string = "x"): string -> (tag + a)
tagged(...tuple(1), tag: "a", tag: "b")
```

```error
Parameter given twice: tag
```

## Spreading tuple with missing required parameter is rejected

```babble
;; skip babblebabble: expects a front-end error
add3(...tuple(1, 2))
```

```error
Missing parameter: c
```

## Pack type parameter rejects self-referential bound

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...: Args) (xs: Args...): int -> (0)
```

```error
# error regex
.*Type error.*|.*variadic.*|.*bound.*
```

## Non-variadic type cannot use ellipsis in tuple type

```babble
;; skip babblebabble: expects a front-end error
def bad = fn (t: tuple of (int...)): int -> (t.size())
```

```error
# error regex
.*Type error.*|.*ellipsis.*|.*variadic.*|.*tuple.*
```

## Optional variadic pack parameter ?... is rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (xs: Args?...): int -> (0)
```

```error
Type error: variadic pack parameter cannot use ?...
```

## Multiple variadic pack parameters in one function are rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (A..., B...) (a: A..., b: B...): int -> (0)
```

```error
More than one variadic parameter: b
```

## Expanding pack into non-variadic generic class parameter is rejected

```babble
;; skip babblebabble: expects a front-end error
def Box of T = class (def v: T) ()
def bad = fn of (Args...) (b: Box of (Args...)): int -> (0)
```

```error
Type error: cannot expand pack into non-variadic type parameter T
```

## Non-tuple type argument for variadic class parameter in annotation is rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn (m: func.Memo of (int, int)): int -> (0)
```

```error
Type error: variadic type parameter Args requires a tuple type argument, got int
```

## Variadic class type annotation rejects elements violating pack bound

```babble
;; skip babblebabble: expects a front-end error
def Bnd of (Ns...: int) = class () ()
def bad = fn (b: Bnd of (tuple of (int, string))): int -> (0)
```

```error
Type error: type argument tuple of (int, string) does not satisfy bound int
```

## Bare variadic type parameter in nullable, union, paren, and fn-type positions is rejected

```babble
;; skip babblebabble: expects a front-end error
def b1 = fn of (Args...) (x: Args?): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Bare variadic type parameter in union type is rejected

```babble
;; skip babblebabble: expects a front-end error
def b2 = fn of (Args...) (x: Args | int): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Bare variadic type parameter in parenthesized type is rejected

```babble
;; skip babblebabble: expects a front-end error
def b3 = fn of (Args...) (x: (Args)): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Bare variadic type parameter in single-arg generic type is rejected

```babble
;; skip babblebabble: expects a front-end error
def b4 = fn of (Args...) (x: list of Args): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Pack expansion of non-variadic type variable in generic class arg is rejected

```babble
;; skip babblebabble: expects a front-end error
def PackHolder of (Args...) = class () ()
def b5 = fn of (T) (h: PackHolder of (T...)): int -> (0)
```

```error
Type error: pack expansion ... requires a variadic type parameter or tuple type, got T
```

## Bare variadic type parameter in function type without ellipsis is rejected

```babble
;; skip babblebabble: expects a front-end error
def b4 = fn of (Args...) (f: fn (Args): int): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Pack rest function call rejects named args

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (f: fn (int, Args...): int, args: Args...): int -> (
    f(1, ...args, x: 2)
)
```

```error
No such parameter: x
```

## Pack rest function call rejects missing fixed prefix before spread

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (f: fn (int, Args...): int, args: Args...): int -> (f(...args))
```

```error
Missing parameter: p0
```

## Pack rest function call rejects concrete tail mismatching abstract pack

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (f: fn (int, Args...): int): int -> (f(1, 2))
```

```error
Type error: expected tuple of (Args...), got tuple of (int)
```

## Spreading concrete tuple into homogeneous rest function

```babble
def sumAll = fn (xs: int...): int -> (var s = 0; for x in xs then (s += x); s)
def p = tuple(10, 20, 30)
assert(sumAll(...p) == 60 and sumAll(1, ...p, 2) == 63)
```

## Explicit tuple factory with pack variable and invalid ellipsis rejection

```babble
def mk = fn of (Args...) (args: shared Args...): tuple of (Args...) -> (
    tuple of (Args...) (...args)
)
assert(mk(1, "a") == tuple(1, "a"))
```

## Explicit tuple factory rejects ellipsis on non-variadic non-tuple type

```babble
;; skip babblebabble: expects a front-end error
tuple of (int...) (1)
```

```error
# error regex
.*cannot expand.*|.*ellipsis.*|.*variadic.*|.*tuple.*
```

## Valid bounded variadic class annotation and variadic forwarding

```babble
def Bnd of (Ns...: int) = class (def xs: tuple of (Ns...)) ()
def mkBnd = fn of (Ns...: int) (xs: shared Ns...): Bnd of (Ns...) -> (Bnd of (Ns...) (xs))
def b: Bnd of (tuple of (int, int)) = mkBnd(3, 4)
assert(b.xs.size() == 2 and b.xs.get(1) == 4)
```

## Bare variadic type parameter inside list and array type is rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (xs: list of Args): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Bare variadic type parameter inside array type is rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (xs: array of Args): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Literal index beyond fixed prefix on open pack tuple yields element union

```babble
def getAt1 = fn of (Rest...) (t: tuple of (int, Rest...)): any? -> (t.get(1))
def wrapTail = fn of (Rest...) (x: int, r: shared Rest...): tuple of (int, Rest..., int) -> (
    tuple(x, ...r, 99)
)
assert(getAt1(tuple(1, "hi")) == "hi" and wrapTail(1, "a", true) == tuple(1, "a", true, 99))
```

## Spreading tuple into single-parameter list function preserves sequence spread

```babble
def sumList = fn (xs: list of int): int -> (var s = 0; for x in xs then (s += x); s)
assert(sumList(...tuple(1, 2, 3)) == 6)
```

## Comparable generic element type variable inside tuple

```babble
def cmpT = fn of (T: int) (a: tuple of (T), b: tuple of (T)): bool -> (a < b)
assert(cmpT(tuple(1), tuple(2)) and not cmpT(tuple(3), tuple(2)))
```

## Mutable tuple splat type annotation and factory preserve mutable element capabilities

```babble
def Box = class (var v: int) ()
def b: mut shared Box = Box(5)
def t: mut tuple of (mut tuple of (Box, int)...) = tuple of (mut tuple of (Box, int)...) (b, 1)
t.get(0).v += 2
assert(b.v == 7 and t.get(1) == 1)
```

## Explicit tuple factory rejects mismatch against abstract pack type

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (): tuple of (Args...) -> (tuple of (Args...) (1, 2))
```

```error
Type error: expected tuple of (Args...), got tuple of (int, int)
```

## Variadic class wrong type argument count is rejected

```babble
;; skip babblebabble: expects a front-end error
def Bnd of (Ns...: int, R) = class () ()
def bad = fn (b: Bnd of (tuple of (int))): int -> (0)
```

```error
# error regex
.*Wrong number of type arguments.*|.*type argument.*
```

## Single-element tuple spread into single-parameter function and sequence spread

```babble
def take1 = fn (x: int): int -> (x + 1)
def sumList = fn (xs: list of int): int -> (var s = 0; for x in xs then (s += x); s)
def fwdList = fn of (Ns...: int) (xs: Ns...): int -> (sumList(...xs))
assert(take1(...tuple(9)) == 10 and fwdList(1, 2, 3) == 6)
```

## Spreading tuple into packRest prefix and optional packRest prefix

```babble
def optPack = fn of (Args...) (a: int = 10, xs: Args...): int -> (a + xs.size())
def prefPack = fn of (Args...) (a: int, xs: Args...): int -> (a + xs.size())
assert(optPack() == 10 and prefPack(...tuple(5, "a", true)) == 7)
```

## Missing required prefix argument in packRest call is rejected

```babble
;; skip babblebabble: expects a front-end error
def reqPack = fn of (Args...) (a: int, xs: Args...): int -> (a)
reqPack()
```

```error
Missing parameter: a
```

## Spreading non-tuple into packRest call is rejected

```babble
;; skip babblebabble: expects a front-end error
def reqPack = fn of (Args...) (a: int, xs: Args...): int -> (a)
reqPack(1, ...list(2))
```

```error
# error regex
.*Type error.*|.*tuple.*
```

## Spreading tuple with extra positional argument and duplicate named parameter

```babble
;; skip babblebabble: expects a front-end error
add2(...tuple(1, 2), 3)
```

```error
Too many parameters: 2 declared, 3 given
```

## Spreading tuple with named argument colliding with positional parameter is rejected

```babble
;; skip babblebabble: expects a front-end error
add2(...tuple(1, 2), a: 9)
```

```error
Parameter given twice: a
```

## Spreading tuple into rest function rejects naming the rest parameter

```babble
;; skip babblebabble: expects a front-end error
def r = fn (xs: int..., tag: string = "x"): string -> (tag)
r(...tuple(1, 2), xs: 3)
```

```error
No such parameter: xs
```

## Generic call with tuple spread, named keyword arg, and pack forwarding

```babble
def genKw = fn of T (x: T, ..., tag: string = "a"): string -> (tag)
def fwdApply = fn of (Args...) (f: fn (Args...): int, xs: Args...): int -> (apply(f, ...xs))
assert(genKw(...tuple(1), tag: "ok") == "ok" and fwdApply(add2, 3, 4) == 7)
```

## Tuple spread into effect-forwarding partial combinator

```babble
def log = fn io (a: int, b: int): int -> (a + b)
def run = fn io (): int -> (
    def p = func.partial(...tuple(log, 10))
    p(5)
)
assert(run() == 15)
```

## Unconstrained return type in generic pack call cannot be inferred

```babble
;; skip babblebabble: expects a front-end error
def uninf = fn of (Args..., R) (xs: Args...): R -> (throw exception("x"))
uninf(1, 2)
```

```error
Missing type: cannot infer type arguments for uninf
```

## Bare variadic type parameter inside tuple type without ellipsis is rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (t: tuple of (Args)): int -> (0)
```

```error
Type error: variadic type parameter Args must be expanded with ...
```

## Tuple type alias in borrowed view and mixed capability tuple parameters

```babble
def Box = class (var v: int) ()
def BoxPair = type tuple of (Box, int)
def readPair = fn (p: BoxPair): int -> (p.get(0).v + p.get(1))
def readMixed = fn (t: tuple of (mut Box, shared Box)): int -> (t.get(0).v + t.get(1).v)
def b: mut shared Box = Box(3)
def fb: shared Box = freeze(Box(4))
assert(readPair(tuple(fb, 2)) == 6 and readMixed(tuple(b, fb)) == 7)
```

## Variadic class with mixed bounded and unbounded type parameters

```babble
def Mix of (Ns...: int, T) = class (def xs: tuple of (Ns...), def v: T) ()
def mkMix = fn of (Ms...: int) (xs: shared Ms...): Mix of (Ms..., string) -> (
    Mix of (Ms..., string) (xs, "ok")
)
def m = mkMix(1, 2)
assert(m.xs.size() == 2 and m.v == "ok")
```

## Variadic class with unknown bound reports unknown type

```babble
;; skip babblebabble: expects a front-end error
def Bad of (Ns...: NoSuchBound) = class () ()
def f = fn (b: Bad of (tuple of (int))): int -> (0)
```

```error
Unknown type: NoSuchBound
```

## Non-generic packRest function type rejects non-tuple spread and missing required prefix

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of (Args...) (f: fn (int, Args...): int): int -> (f(1, ...list(2)))
```

```error
# error regex
.*cannot spread.*|.*Type error.*|.*tuple.*
```

## Non-generic packRest function type rejects omitted optional prefix with empty abstract pack

```babble
;; skip babblebabble: expects a front-end error
def okOpt = fn of (Args...) (f: fn (a: int = ..., xs: Args...): int): int -> (f())
```

```error
Type error: expected tuple of (Args...), got tuple of ()
```

## Non-generic packRest function type rejects missing required prefix

```babble
;; skip babblebabble: expects a front-end error
def badReq = fn of (Args...) (f: fn (int, Args...): int): int -> (f())
```

```error
Missing parameter: p0
```

## Non-variadic type parameter with ellipsis in tuple type is rejected

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of T (t: tuple of (T...)): int -> (0)
```

```error
# error regex
.*cannot expand.*|.*variadic.*|.*ellipsis.*|.*tuple.*
```

## Single-element tuple of mutable class in borrowed view and stored field

```babble
def Box = class (var v: int) ()
def H = class (def t: tuple of Box) ()
def read1 = fn (t: tuple of Box): int -> (t.get(0).v)
def h = H(tuple(freeze(Box(8))))
assert(read1(h.t) == 8)
```

## Type alias to borrowed class in tuple type and stored borrowed tuple alias rejection

```babble
;; skip babblebabble: expects a front-end error
def Box = class (var v: int) ()
def BBox = type borrowed Box
def BadPair = type tuple of (BBox, int)
def H = class (def p: BadPair) ()
```

```error
# error regex
.*borrowed.*
```
