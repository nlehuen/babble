# Dead exceptions, self-operations, duplicate branches, and unreachable control-flow checks

References: `BIP066-I3`, `E0314` (`DeadException`), `W0013` (`SelfAssignment`, `SelfComparison`, `IdentityBinaryExpression`), `W0014` (`DuplicateBranches`), `W0015` (`UnreachableCode`, `EmptyCatch`, `FinallyAbruptThrow`), `TypedBugPatternAnalyzer`, `SourceTokens`.

## Unthrown Java exception constructor in statement position reports E0314

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: int): int -> (
    if x < 0 then (java.lang.IllegalArgumentException("neg"))
    x
)
println(bad(1))
```

```error
Dead exception: constructed java.lang.IllegalArgumentException is never thrown or stored (prefix with 'throw ')
```

## Unthrown built-in Babble exception in statement position reports E0314

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: int): int -> (
    if x < 0 then (exception("bad"))
    x
)
println(bad(1))
```

```error
Dead exception: constructed exception is never thrown or stored (prefix with 'throw ')
```

## Stored, returned, or discarded exception instances compile cleanly

```babble
;; skip interpreter-lean: unsupported: member getMessage of exception
def mk = fn (msg: string): mut unique exception -> (
    def e = exception(msg)
    discard(exception("ignored"))
    e
)
assert(mk("ok").getMessage() == "ok")
```

## Local, Babble field, and Java field self-assignments emit W0013

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: stuck: No such name: java
;; skip wasm, native: not portable: java.awt.Point
def Box = class (var v: int) (
    def touch = fn mut () -> (this.v = this.v)
)
def run = fn io (): int -> (
    var x = 5
    x = x
    def b = Box(3)
    b.touch()
    def pt = java.awt.Point(1, 2)
    pt.x = pt.x
    x + b.v + pt.x
)
assert(run() == 9)
```

```stderr
Warning: Self-assignment to field 'v' has no effect
Warning: Self-assignment to 'x' has no effect
Warning: Self-assignment to field 'x' has no effect
```

## Self-comparisons and identity binary/boolean operations emit W0013

```babble
;; skip babblebabble: expects front-end warnings
def check = fn (x: int, flag: bool): int -> (
    def c1 = if (x == x) and (flag or flag) then (1) else (0)
    def c2 = (x - x) + (x ^ x) + (x & x) + (x | x)
    c1 + c2
)
assert(check(4, true) == 9)
```

```stderr
Warning: Self-comparison using '==' ('x')
Warning: Identical operands on 'or' ('flag')
Warning: Identical operands on '-' ('x')
Warning: Identical operands on '^' ('x')
Warning: Identical operands on '&' ('x')
Warning: Identical operands on '|' ('x')
```

## Floating-point NaN-producing d - d and d / d are exempted while d == d and integer n / n warn

`d - d` and `d / d` are `NaN` rather than `0` and `1` when `d` is infinite or `NaN`, and `d / d` also when `d` is `0`. `n / n` on an `int` is `1.0` unless `n` is `0`, so it still warns.

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: float literal
def nanOps = fn (d: double, f: float, n: int): bool -> (
    def z = d - d
    def nanVal = (d - d) / (d - d)
    def one = d / d + f / f
    def selfEq = d == d
    def ratio = n / n
    java.lang.Double.isNaN(nanVal) and z == 0.0 and one == 2.0 and selfEq and ratio == 1.0
)
assert(nanOps(3.5, 2.0f, 4))
```

```stderr
Warning: Self-comparison using '==' ('d')
Warning: Identical operands on '/' ('n')
```

## Impure calls and literally (...) do not trigger W0013

```babble
var seq = 0
def next = fn io (): int -> (seq += 1; seq)
assert(next() != next() and literally (7 - 7) == 0)
```

## Duplicate if/else branches and duplicate adjacent match arms emit W0014

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'match'
def classify = fn (c: bool, n: int): int -> (
    def a = if c then (n * 2 + 1) else (n * 2 + 1)
    def b = match n
        case 1 then (a + 10)
        case 2 then (a + 10)
        else (0)
    a + b
)
assert(classify(true, 1) == 16)
```

```stderr
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
Warning: Duplicate adjacent match arms: body is identical to previous arm (combine patterns with '|')
```

## Unreachable statements after return, throw, and diverging if/else emit W0015

```babble
;; skip babblebabble: expects front-end warnings
def f = fn (c: bool): int -> (
    if c then (return 1) else (return 2)
    42
)
assert(f(true) == 1 and f(false) == 2)
```

```stderr
Warning: Unreachable statement after diverging control flow
```

## Empty catch block warns W0015 while documented comment inside catch opts out

```babble
;; skip babblebabble: expects front-end warnings
def run = fn (x: int): int -> (
    try (discard(10 // x)) catch _ then ()
    try (discard(10 // x)) catch _ then (
        ;; intentionally ignored
    )
    1
)
assert(run(0) == 1)
```

```stderr
Warning: Empty 'catch' block silently swallows exceptions
```

## Uncaught throw nested inside match, while, and local decl in finally emits W0015

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'match'
def f1 = fn (n: int): int -> (
    try (n) finally (
        match n case 1 then (throw exception("m")) else ()
    )
)
def f2 = fn (c: bool): int -> (
    try (1) finally (
        while c then (def _ = (throw exception("w")))
    )
)
assert(f1(0) + f2(false) == 1)
```

```stderr
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
```

## Structural duplicate branch equivalence across blocks, local bindings, fields, and nested ifs emits W0014

```babble
;; skip babblebabble: expects front-end warnings
def Pt = record (x: int, y: int) ()
def dup = fn (c: bool, p: Pt): int -> (
    if c then (
        def t = p.x + 1
        t * (if p.y > 0 then (2) else (1))
    ) else (
        def t = p.x + 1
        t * (if p.y > 0 then (2) else (1))
    )
)
assert(dup(true, Pt(3, 1)) == 8)
```

```stderr
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
```

## Uncaught throw inside finally emits W0015 while caught throw inside finally stays clean

```babble
;; skip babblebabble: expects front-end warnings
def okFinally = fn (): int -> (
    try (1) finally (
        try (throw exception("inner")) catch _ then (
            ;; handled locally
        )
    )
)
def badFinally = fn (c: bool): int -> (
    try (1) finally (
        if c then (throw exception("override"))
    )
)
assert(okFinally() == 1 and badFinally(false) == 1)
```

```stderr
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
```

## Duplicate branches across method calls, collections, and mutations emit W0014

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'list'
def Tag = enum (def A; def B)
def Box = class (var v: int) (
    def add = fn (k: int): int -> (this.v + k)
    def dup = fn mut (c: bool): int -> (
        if c then (this.v = 1; this.add(list(Tag.A).size())) else (this.v = 1; this.add(list(Tag.A).size()))
    )
)
assert(Box(0).dup(true) == 2)
```

```stderr
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
```

## Duplicate branches across casts, non-null assertions, and Java calls emit W0014

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'as'
def dup = fn (c: bool, x: any, opt: int?): int -> (
    if c then ((x as int) + opt! + java.lang.Math.abs(-2)) else ((x as int) + opt! + java.lang.Math.abs(-2))
)
assert(dup(true, 3, 4) == 9)
```

```stderr
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
```

## Duplicate branches across break, continue, unary, and logic operations emit W0014

```babble
;; skip babblebabble: expects front-end warnings
def loopDup = fn (c: bool, f: bool): int -> (
    var acc = 0
    for i in 0..<3 then (
        if i == 0 then (if c then (continue) else (continue))
        if i == 2 then (if c then (break) else (break))
        acc += if c then (if not f and c then (-i) else (0)) else (if not f and c then (-i) else (0))
    )
    acc
)
assert(loopDup(true, false) == -1)
```

```stderr
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
```

## Duplicate branches across return and throw jumps emit W0014

```babble
;; skip babblebabble: expects front-end warnings
def jumpDup = fn (c: bool, n: int): int -> (
    def err = exception("e")
    if n < 0 then (if c then (throw err) else (throw err))
    if c then (return n + 1) else (return n + 1)
)
assert(jumpDup(true, 5) == 6)
```

```stderr
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
```

## Pure self-comparisons across fields, Java fields, and unary ops emit W0013

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: stuck: No such name: java
;; skip wasm, native: not portable: java.awt.Point
def C = class (def a: int) (
    def chk = fn io (p: java.awt.Point, b: bool): bool -> (
        (this == this) and (this.a == this.a) and (p.x == p.x) and ((-this.a) == (-this.a)) and ((not b) == (not b))
    )
)
assert(C(2).chk(java.awt.Point(1, 2), true))
```

```stderr
Warning: Self-comparison using '==' ('this')
Warning: Self-comparison using '==' ('this.a')
Warning: Self-comparison using '==' ('p.x')
Warning: Self-comparison using '==' ('-this.a')
Warning: Self-comparison using '==' ('notb')
```

## Uncaught throw nested inside for, assign, field write, and literally in finally emits W0015

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'list'
def Holder = class (var f: int) ()
def f = fn (xs: list of int): int -> (
    def h = Holder(0)
    var v = 0
    try (1) finally (
        for _ in xs then (v = literally (throw exception("for")))
        if xs.size() == 99 then (h.f = (throw exception("fw")))
    )
)
assert(f(list of int()) == 1 and f(list of int()) > 0)
```

```stderr
Warning: Variable 'v' is assigned or updated, but its value is never read
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
```

## Java field self-assignment, duplicate TypeTest and JavaFieldRead branches, and union or Number NaN self-comparisons

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'is'
;; skip wasm, native: not portable: java.awt.Point
def chk = fn io (p: mut java.awt.Point, raw: any, u: int | double, num: java.lang.Number, c: bool): int -> (
    p.x = p.x
    def ok = not (u != u) and not (num != num)
    def d = if c then (if raw is string then (p.x) else (0)) else (if raw is string then (p.x) else (0))
    (if ok then (1) else (0)) + d
)
assert(chk(java.awt.Point(3, 4), "hi", 1.5, java.math.BigInteger.ONE, true) == 4)
```

```stderr
Warning: Self-assignment to field 'x' has no effect
Warning: Self-comparison using '!=' ('u')
Warning: Self-comparison using '!=' ('num')
Warning: Duplicate if/else branches: 'then' and 'else' have identical bodies
```

## Uncaught throws nested inside catchless try and match arm inside finally emit W0015

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'match'
def ct = fn (c: bool, n: int): int -> (
    def t1 = try (1) finally (if not c then (try (throw exception("i")) finally ()))
    def t2 = try (1) finally (if not c then (match c case false then (throw exception("m")) else ()))
    def t3 = try (1) finally (if not c then (forever (throw exception("f"))))
    def ne = if n <> n then (1) else (0)
    t1 + t2 + t3 + ne
)
assert(ct(true, 5) == 3)
```

```stderr
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
Warning: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
Warning: Self-comparison using '<>' ('n')
```
