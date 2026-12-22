# Dead exceptions, self-operations, duplicate branches, and unreachable control-flow checks

References: `BIP066-I3`, `E0314` (`DeadException`), `W0013` (`SelfAssignment`, `SelfComparison`, `IdentityBinaryExpression`), `W0014` (`DuplicateBranches`), `W0015` (`UnreachableCode`, `EmptyCatch`, `FinallyAbruptThrow`), `TypedBugPatternAnalyzer`, `SourceTokens`.

## Unthrown Java exception constructor in statement position reports E0314

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: int): int -> (
    if x < 0 then (java.lang.IllegalArgumentException("neg"))
    x
)
println(bad(1))
```

```diagnostic
error[E0314]: Dead exception: constructed java.lang.IllegalArgumentException is never thrown or stored (prefix with 'throw ')
  --> <input>:2:20
   |
 2 |     if x < 0 then (java.lang.IllegalArgumentException("neg"))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ constructed exception is immediately discarded
   |
   = help: prefix with 'throw ' to raise this exception
```

## Unthrown built-in Babble exception in statement position reports E0314

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: int): int -> (
    if x < 0 then (exception("bad"))
    x
)
println(bad(1))
```

```diagnostic
error[E0314]: Dead exception: constructed exception is never thrown or stored (prefix with 'throw ')
  --> <input>:2:20
   |
 2 |     if x < 0 then (exception("bad"))
   |                    ^^^^^^^^^^^^^^^^ constructed exception is immediately discarded
   |
   = help: prefix with 'throw ' to raise this exception
```

## Stored, returned, or discarded exception instances compile cleanly

```babble
# skip interpreter-lean: unsupported: member getMessage of exception
def mk = fn (msg: string): mut unique exception -> (
    def e = exception(msg)
    discard(exception("ignored"))
    e
)
assert(mk("ok").getMessage() == "ok")
```

## Local, Babble field, and Java field self-assignments emit W0013

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.awt.Point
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

```diagnostic
warning[W0013]: Self-assignment to field 'v' has no effect
  --> <input>:2:31
   |
 2 |     def touch = fn mut () -> (this.v = this.v)
   |                               ^^^^^^^^^^^^^^^ assigns 'v' to itself

warning[W0013]: Self-assignment to 'x' has no effect
  --> <input>:6:5
   |
 6 |     x = x
   |     ^^^^^ assigns 'x' to itself

warning[W0013]: Self-assignment to field 'x' has no effect
  --> <input>:10:5
   |
10 |     pt.x = pt.x
   |     ^^^^^^^^^^^ assigns 'x' to itself
```

## Self-comparisons and identity binary/boolean operations emit W0013

```babble
# skip babblebabble: expects front-end warnings
def check = fn (x: int, flag: bool): int -> (
    def c1 = if (x == x) and (flag or flag) then (1) else (0)
    def c2 = (x - x) + (x ^ x) + (x & x) + (x | x)
    c1 + c2
)
assert(check(4, true) == 9)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:2:18
   |
 2 |     def c1 = if (x == x) and (flag or flag) then (1) else (0)
   |                  ^^^^^^ both sides of '==' are identical

warning[W0013]: Identical operands on 'or' ('flag')
  --> <input>:2:31
   |
 2 |     def c1 = if (x == x) and (flag or flag) then (1) else (0)
   |                               ^^^^^^^^^^^^ duplicate 'or' operand

warning[W0013]: Identical operands on '-' ('x')
  --> <input>:3:15
   |
 3 |     def c2 = (x - x) + (x ^ x) + (x & x) + (x | x)
   |               ^^^^^ both operands of '-' are identical

warning[W0013]: Identical operands on '^' ('x')
  --> <input>:3:25
   |
 3 |     def c2 = (x - x) + (x ^ x) + (x & x) + (x | x)
   |                         ^^^^^ both operands of '^' are identical

warning[W0013]: Identical operands on '&' ('x')
  --> <input>:3:35
   |
 3 |     def c2 = (x - x) + (x ^ x) + (x & x) + (x | x)
   |                                   ^^^^^ both operands of '&' are identical

warning[W0013]: Identical operands on '|' ('x')
  --> <input>:3:45
   |
 3 |     def c2 = (x - x) + (x ^ x) + (x & x) + (x | x)
   |                                             ^^^^^ both operands of '|' are identical
```

## Floating-point NaN-producing d - d and d / d are exempted while d == d and integer n / n warn

`d - d` and `d / d` are `NaN` rather than `0` and `1` when `d` is infinite or `NaN`, and `d / d` also when `d` is `0`. `n / n` on an `int` is `1.0` unless `n` is `0`, so it still warns.

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: float literal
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

```diagnostic
warning[W0013]: Self-comparison using '==' ('d')
  --> <input>:5:18
   |
 5 |     def selfEq = d == d
   |                  ^^^^^^ both sides of '==' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN

warning[W0013]: Identical operands on '/' ('n')
  --> <input>:6:17
   |
 6 |     def ratio = n / n
   |                 ^^^^^ both operands of '/' are identical
```

## Impure calls and literally (...) do not trigger W0013

```babble
var seq = 0
def next = fn io (): int -> (seq += 1; seq)
assert(next() != next() and literally (7 - 7) == 0)
```

## Duplicate if/else branches and duplicate adjacent match arms emit W0014

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'match'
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

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:2:13
   |
 2 |     def a = if c then (n * 2 + 1) else (n * 2 + 1)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code

warning[W0014]: Duplicate adjacent match arms: body is identical to previous arm (combine patterns with '|')
  --> <input>:5:9
   |
 5 |         case 2 then (a + 10)
   |         ^^^^^^^^^^^^^^^^^^^^ identical body to preceding 'case' arm
   |
   = help: merge both cases into an OR-pattern 'case P1 | P2 then'
```

## Unreachable statements after return, throw, and diverging if/else emit W0015

```babble
# skip babblebabble: expects front-end warnings
def f = fn (c: bool): int -> (
    if c then (return 1) else (return 2)
    42
)
assert(f(true) == 1 and f(false) == 2)
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:3:5
   |
 3 |     42
   |     ^^ never executed
```

## Empty catch block warns W0015 while documented comment inside catch opts out

```babble
# skip babblebabble: expects front-end warnings
def run = fn (x: int): int -> (
    try (discard(10 // x)) catch _ ()
    try (discard(10 // x)) catch _ (
        # intentionally ignored
    )
    1
)
assert(run(0) == 1)
```

```diagnostic
warning[W0015]: Empty 'catch' block silently swallows exceptions
  --> <input>:2:28
   |
 2 |     try (discard(10 // x)) catch _ ()
   |                            ^^^^^^^^^^ swallows caught exception silently
   |
   = help: document why the exception is ignored with a '#' comment inside the block or call 'discard(...)'
```

## Uncaught throw nested inside match, while, and local decl in finally emits W0015

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'match'
def f1 = fn (n: int): int -> (
    try (n) finally (
        match n case 1 then (throw exception("m")) else ()
    )
)
def f2 = fn (c: bool): int -> (
    try (1) finally (
        while c do (def _ = (throw exception("w")))
    )
)
assert(f1(0) + f2(false) == 1)
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:3:30
   |
 3 |         match n case 1 then (throw exception("m")) else ()
   |                              ^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'

warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:8:30
   |
 8 |         while c do (def _ = (throw exception("w")))
   |                              ^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## Structural duplicate branch equivalence across blocks, local bindings, fields, and nested ifs emits W0014

```babble
# skip babblebabble: expects front-end warnings
def Pt = record (x: int, y: int)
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

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:3:5
   |
 3 | |     if c then (
 4 | |         def t = p.x + 1
   | ...
 8 | |         t * (if p.y > 0 then (2) else (1))
 9 | |     )
   | |^ both branches execute identical code
```

## Uncaught throw inside finally emits W0015 while caught throw inside finally stays clean

```babble
# skip babblebabble: expects front-end warnings
def okFinally = fn (): int -> (
    try (1) finally (
        try (throw exception("inner")) catch _ (
            # handled locally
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

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:10:20
   |
10 |         if c then (throw exception("override"))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## Duplicate branches across method calls, collections, and mutations emit W0014

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
def Tag = enum (def A; def B)
def Box = class (var v: int) (
    def add = fn (k: int): int -> (this.v + k)
    def dup = fn mut (c: bool): int -> (
        if c then (this.v = 1; this.add(list(Tag.A).size())) else (this.v = 1; this.add(list(Tag.A).size()))
    )
)
assert(Box(0).dup(true) == 2)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:5:9
   |
 5 |         if c then (this.v = 1; this.add(list(Tag.A).size())) else (this.v = 1; this.add(list(Tag.A).size()))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Duplicate branches across casts, non-null assertions, and Java calls emit W0014

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'as'
def dup = fn (c: bool, x: any, opt: int?): int -> (
    if c then ((x as int) + opt! + java.lang.Math.abs(-2)) else ((x as int) + opt! + java.lang.Math.abs(-2))
)
assert(dup(true, 3, 4) == 9)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:2:5
   |
 2 |     if c then ((x as int) + opt! + java.lang.Math.abs(-2)) else ((x as int) + opt! + java.lang.Math.abs(-2))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Duplicate branches across break, continue, unary, and logic operations emit W0014

```babble
# skip babblebabble: expects front-end warnings
def loopDup = fn (c: bool, f: bool): int -> (
    var acc = 0
    for i in 0..<3 do (
        if i == 0 then (if c then (continue) else (continue))
        if i == 2 then (if c then (break) else (break))
        acc += if c then (if not f and c then (-i) else (0)) else (if not f and c then (-i) else (0))
    )
    acc
)
assert(loopDup(true, false) == -1)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:4:25
   |
 4 |         if i == 0 then (if c then (continue) else (continue))
   |                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code

warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:5:25
   |
 5 |         if i == 2 then (if c then (break) else (break))
   |                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code

warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:6:16
   |
 6 |         acc += if c then (if not f and c then (-i) else (0)) else (if not f and c then (-i) else (0))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Duplicate branches across return and throw jumps emit W0014

```babble
# skip babblebabble: expects front-end warnings
def jumpDup = fn (c: bool, n: int): int -> (
    def err = exception("e")
    if n < 0 then (if c then (throw err) else (throw err))
    if c then (return n + 1) else (return n + 1)
)
assert(jumpDup(true, 5) == 6)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:3:20
   |
 3 |     if n < 0 then (if c then (throw err) else (throw err))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code

warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:4:5
   |
 4 |     if c then (return n + 1) else (return n + 1)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Pure self-comparisons across fields, Java fields, and unary ops emit W0013

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.awt.Point
def C = class (def a: int) (
    def chk = fn io (p: java.awt.Point, b: bool): bool -> (
        (this == this) and (this.a == this.a) and (p.x == p.x) and ((-this.a) == (-this.a)) and ((not b) == (not b))
    )
)
assert(C(2).chk(java.awt.Point(1, 2), true))
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('this')
  --> <input>:3:10
   |
 3 |         (this == this) and (this.a == this.a) and (p.x == p.x) and ((-this.a) == (-this.a)) and ((not b) == (not b))
   |          ^^^^^^^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('this.a')
  --> <input>:3:29
   |
 3 |         (this == this) and (this.a == this.a) and (p.x == p.x) and ((-this.a) == (-this.a)) and ((not b) == (not b))
   |                             ^^^^^^^^^^^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('p.x')
  --> <input>:3:52
   |
 3 |         (this == this) and (this.a == this.a) and (p.x == p.x) and ((-this.a) == (-this.a)) and ((not b) == (not b))
   |                                                    ^^^^^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('-this.a')
  --> <input>:3:69
   |
 3 |         (this == this) and (this.a == this.a) and (p.x == p.x) and ((-this.a) == (-this.a)) and ((not b) == (not b))
   |                                                                     ^^^^^^^^^^^^^^^^^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('notb')
  --> <input>:3:98
   |
 3 |         (this == this) and (this.a == this.a) and (p.x == p.x) and ((-this.a) == (-this.a)) and ((not b) == (not b))
   |                                                                                                  ^^^^^^^^^^^^^^^^^^ both sides of '==' are identical
```

## Uncaught throw nested inside for, assign, field write, and literally in finally emits W0015

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
def Holder = class (var f: int)
def f = fn (xs: list of int): int -> (
    def h = Holder(0)
    var v = 0
    try (1) finally (
        for _ in xs do (v = literally (throw exception("for")))
        if xs.size() == 99 then (h.f = (throw exception("fw")))
    )
)
assert(f(list of int()) == 1 and f(list of int()) > 0)
```

```diagnostic
warning[W0017]: Variable 'v' is assigned or updated, but its value is never read
  --> <input>:4:5
   |
 4 |     var v = 0
   |     ^^^^^^^^^ modified but never read

warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:6:40
   |
 6 |         for _ in xs do (v = literally (throw exception("for")))
   |                                        ^^^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## Java field self-assignment, duplicate TypeTest and JavaFieldRead branches, and union or Number NaN self-comparisons

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
# skip wasm: not portable: java.awt.Point
def chk = fn io (p: mut java.awt.Point, raw: any, u: int | double, num: java.lang.Number, c: bool): int -> (
    p.x = p.x
    def ok = not (u != u) and not (num != num)
    def d = if c then (if raw is string then (p.x) else (0)) else (if raw is string then (p.x) else (0))
    (if ok then (1) else (0)) + d
)
assert(chk(java.awt.Point(3, 4), "hi", 1.5, java.math.BigInteger.ONE, true) == 4)
```

```diagnostic
warning[W0013]: Self-assignment to field 'x' has no effect
  --> <input>:2:5
   |
 2 |     p.x = p.x
   |     ^^^^^^^^^ assigns 'x' to itself

warning[W0013]: Self-comparison using '!=' ('u')
  --> <input>:3:19
   |
 3 |     def ok = not (u != u) and not (num != num)
   |                   ^^^^^^ both sides of '!=' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN

warning[W0013]: Self-comparison using '!=' ('num')
  --> <input>:3:36
   |
 3 |     def ok = not (u != u) and not (num != num)
   |                                    ^^^^^^^^^^ both sides of '!=' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN

warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:4:13
   |
 4 |     def d = if c then (if raw is string then (p.x) else (0)) else (if raw is string then (p.x) else (0))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Uncaught throws nested inside catchless try and match arm inside finally emit W0015

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'match'
def ct = fn (c: bool, n: int): int -> (
    def t1 = try (1) finally (if not c then (try (throw exception("i")) finally ()))
    def t2 = try (1) finally (if not c then (match c case false then (throw exception("m")) else ()))
    def t3 = try (1) finally (if not c then (forever (throw exception("f"))))
    def ne = if n != n then (1) else (0)
    t1 + t2 + t3 + ne
)
assert(ct(true, 5) == 3)
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:2:51
   |
 2 |     def t1 = try (1) finally (if not c then (try (throw exception("i")) finally ()))
   |                                                   ^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'

warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:3:71
   |
 3 |     def t2 = try (1) finally (if not c then (match c case false then (throw exception("m")) else ()))
   |                                                                       ^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'

warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:4:55
   |
 4 |     def t3 = try (1) finally (if not c then (forever (throw exception("f"))))
   |                                                       ^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'

warning[W0013]: Self-comparison using '!=' ('n')
  --> <input>:5:17
   |
 5 |     def ne = if n != n then (1) else (0)
   |                 ^^^^^^ both sides of '!=' are identical
```
