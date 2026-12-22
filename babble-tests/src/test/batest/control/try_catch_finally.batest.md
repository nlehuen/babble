# Exception handling: try, catch, finally, throw, and core exception type

References: BIP028 (D1-D6, D9), ControlAndOpEmitter.emitTry, HirTryNormalize, Interpreter

```babble
# babble preamble
def AppError = interface (
    def code: fn (): int
)
def ParseError = record (line: int, msg: string) implements AppError (
    def code = fn (): int -> (400)
)
def NotFound = record (id: string) implements AppError (
    def code = fn (): int -> (404)
)

def parse = fn io (s: string): int -> (
    java.lang.Integer.parseInt(s)
)

def throwIO = fn (msg: string): int -> (
    throw java.io.IOException(msg)
)
```

```skip
babblebabble: uses Java classes; expects a front-end error; expects front-end warnings
```

## Case 1

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.NumberFormatException
def a = try (parse("42")) catch: java.lang.NumberFormatException (-1)
def b = try (parse("bad")) catch: java.lang.NumberFormatException (-1)
assert(a == 42)
assert(b == -1)
```

## Checked Java exception propagates directly without checked-exception ceremony

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.IOException
def msg = try (
    throwIO("disk full")
    "ok"
) catch e: java.io.IOException (
    e.getMessage()
)
assert(msg == "disk full")
```

## JVM array and null exceptions caught by their real Java types

```babble
# skip interpreter-lean: unsupported: 'array'
# skip wasm: not portable: java.lang.ArrayIndexOutOfBoundsException
def a = (array of int).of(1, 2)
def oob = try (a.get(5)) catch: java.lang.ArrayIndexOutOfBoundsException (-1)
assert(oob == -1)
def s: string? = null
def npe = try (s!.length()) catch e: exception (e.getMessage())
assert(npe == "Type error: expected string, got null")
```

## Core exception type: construction, catching, is check, and first-class reference

```babble
# skip interpreter-lean: unsupported: 'is'
# skip wasm: not portable: java.io.IOException
def E = exception
def ex = E("boom")
assert(ex is exception)
assert(ex is java.lang.RuntimeException)
def caught = try (
    throw exception("bad port", java.io.IOException("root"))
) catch e: exception (
    "" + e.getMessage() + "|" + e.getCause()!.getMessage()
)
assert(caught == "bad port|root")
```

```diagnostic
warning[W0004]: Redundant type test: exception is always exception
  --> <input>:20:8
   |
20 | assert(ex is exception)
   |        ^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: exception is always java.lang.RuntimeException
  --> <input>:21:8
   |
21 | assert(ex is java.lang.RuntimeException)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## assert(false, ...) throws core exception

```babble
# skip interpreter-lean: unsupported: member getMessage of exception
# skip wasm: not portable: java.lang.Integer.parseInt
def msg = try (
    assert(false, "broken")
    "ok"
) catch e: exception (
    e.getMessage()
)
assert(msg == "broken")
```

## Checked cast failure throws core exception

```babble
# skip interpreter-lean: unsupported: 'as'
# skip wasm: not portable: java.lang.Integer.parseInt
def x: any = "hello"
def caught = try (
    x as int
    false
) catch: exception (
    true
)
assert(caught)
```

## PrintFunction rethrows IOException directly (BIP028-D3)

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.Writer.nullWriter
def w = java.io.Writer.nullWriter()
w.close()
assert(try (println("hi", to: w); false) catch: java.io.IOException (true))
```

## Custom Babble record and interface catching

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
# skip wasm: not portable: java.lang.Integer.parseInt
def r1 = try (throw ParseError(3, "bad")) catch e: ParseError (e.line * 10 + e.code())
def r2 = try (throw NotFound("u1")) catch e: AppError (e.code())
assert(r1 == 430)
assert(r2 == 404)
```

## ThrownException isolation: catch java.lang.Exception skips Babble nominal values (BIP028-D2)

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
# skip wasm: not portable: java.lang.Integer.parseInt
def r = try (
    throw ParseError(7, "x")
) catch: java.lang.Exception (
    1
) catch e: ParseError (
    e.line
)
assert(r == 7)
```

## catch java.lang.RuntimeException also skips Babble values in any order

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
# skip wasm: not portable: java.lang.Integer.parseInt
def r = try (
    throw ParseError(9, "x")
) catch: java.lang.RuntimeException (
    1
) catch e: ParseError (
    e.line
)
assert(r == 9)
```

## Unmatched Babble value escapes past Java Exception catch while running finally

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
# skip wasm: not portable: java.lang.Integer.parseInt
var ran = false
def outer = try (
    try (
        throw ParseError(5, "esc")
    ) catch: java.lang.Exception (
        0
    ) finally (
        ran = true
    )
) catch e: ParseError (
    e.line
)
assert(ran)
assert(outer == 5)
```

## Explicit java.lang.Throwable catches ThrownException as a Throwable (not unwrapped)

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
# skip wasm: not portable: java.lang.Integer.parseInt
def msg = try (
    throw ParseError(2, "hi")
) catch e: java.lang.Throwable (
    e.getMessage()
)
assert(msg == "ParseError(line: 2, msg: hi)")
```

## Uncaught Babble thrown value formats cleanly at script boundary

```babble
# skip interpreter-lean: expects a front-end error
# skip wasm: not portable: java.lang.Integer.parseInt
throw ParseError(4, "nope")
```

```error
ParseError(line: 4, msg: nope)
```

## Multi-catch union with is narrowing

```babble
# skip interpreter-lean: unsupported: 'is'
# skip wasm: not portable: java.lang.Integer.parseInt
def f = fn (w: int): string -> (
  try (
    if w == 0 then (throw ParseError(1, "p"))
    else if w == 1 then (throw NotFound("k"))
    else (throwIO("x"))
    ""
  ) catch e: ParseError | NotFound | java.io.IOException (
    if e is ParseError then ("P" + e.line)
    else if e is NotFound then ("N" + e.id)
    else ("I" + e.getMessage())
  )
)
assert(f(0) + f(1) + f(2) == "P1NkIx")
```

## Untyped catch catches Java Exception, core exception, and Babble values, and allows rethrow

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Integer.parseInt
def f = fn io (k: int): int -> (
  try (
    try (
      if k == 0 then (parse("x"))
      else if k == 1 then (throw exception("e"))
      else (throw NotFound("z"))
    ) catch e (throw e)
  ) catch: java.lang.NumberFormatException (10)
  catch: exception (20)
  catch e: NotFound (e.code())
)
assert(f(0) == 10 and f(1) == 20 and f(2) == 404)
```

## Untyped catch excludes java.lang.Error (BIP028-D4)

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.AssertionError
def r = try (
    try (
        throw java.lang.AssertionError("fatal")
    ) catch (
        1
    )
) catch _: java.lang.Error (
    2
)
assert(r == 2)
```

## Explicit Error catch after untyped catch is reachable and matches Error

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.AssertionError
def r = try (
    throw java.lang.AssertionError("boom")
) catch (
    1
) catch: java.lang.Error (
    2
)
assert(r == 2)
```

## Primitive unboxing and numeric widening across try and catch branches

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.NumberFormatException
def d: double = try (parse("3")) catch: java.lang.NumberFormatException (1.5)
def d2: double = try (parse("x")) catch: java.lang.NumberFormatException (1.5)
assert(d == 3.0 and d2 == 1.5)
```

## HirTryNormalize: try inside binary RHS, call args, and constructor args

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.IOException
def add = fn (a: int, b: int, c: int): int -> (a + b + c)
def x = 10 + try (parse("x")) catch (5)
def y = add(1, try (parse("2")) catch (0), try (parse("x")) catch (3))
def p = ParseError(1, try (throwIO("x"); "a") catch: java.io.IOException ("b"))
assert(x == 15 and y == 6 and p.msg == "b")
```

## HirTryNormalize: try inside field assignment, compound assignment, and safe call

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.NumberFormatException
def Box = class (var v: int)
def b = Box(10)
b.v = try (parse("bad")) catch: java.lang.NumberFormatException (20)
b.v += try (parse("5")) catch: java.lang.NumberFormatException (0)
def s: string? = null
def z = s?.substring(try (throwIO("never")) catch: java.io.IOException (0))
assert(b.v == 25 and z == null)
```

## Closure capturing catch parameter promotes e to Cell

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Integer.parseInt
def makeReader = fn io (s: string): fn volatile (): string -> (
    try (
        parse(s)
        fn (): string -> ("ok")
    ) catch e: java.lang.NumberFormatException (
        fn volatile (): string -> ("err:" + e.getClass().getSimpleName())
    )
)
assert(makeReader("5")() == "ok")
assert(makeReader("x")() == "err:NumberFormatException")
```

## finally runs on normal exit and discards its value

```babble
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.lang.Integer.parseInt
def log = list of string()
var v = try (
    log.add("try")
    99
) finally (
    log.add("finally")
)
assert(v == 99 and log == list("try", "finally"))
```

## return evaluates its expression BEFORE finally runs (BIP028-D6)

```babble
# skip wasm: not portable: java.lang.Integer.parseInt
def f = fn (): int -> (
    var x = 10
    try (
        return x
    ) finally (
        x = 99
    )
)
assert(f() == 10)
```

## Nested finally blocks run innermost to outermost on return

```babble
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.lang.Integer.parseInt
def log = list of string()
def f = fn io (): int -> (
    try (
        try (
            log.add("body")
            return 7
        ) finally (
            log.add("inner")
        )
    ) finally (
        log.add("outer")
    )
)
assert(f() == 7 and log == list("body", "inner", "outer"))
```

## If inner finally throws during return, outer finally STILL runs (range splitting)

```babble
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.lang.Integer.parseInt
def log = list of string()
def f = fn io (): int -> (
    try (
        try (
            return 7
        ) finally (
            log.add("inner")
            throw exception("inner-fail")
        )
    ) finally (
        log.add("outer")
    )
)
def msg = try (f(); "none") catch e: exception (e.getMessage())
assert(msg == "inner-fail" and log == list("inner", "outer"))
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:25:13
   |
25 |             throw exception("inner-fail")
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## break and continue unwind inner finally blocks without running outer finally

```babble
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.lang.Integer.parseInt
def log = list of string()
def res = try (
    var i = 0
    while i < 3 do (
        i += 1
        try (
            if i == 1 then (continue)
            if i == 2 then (break 42)
        ) finally (
            log.add("fin" + i)
        )
    )
) finally (
    log.add("outer")
)
assert(res == 42 and log == list("fin1", "fin2", "outer"))
```

## Automatic addSuppressed when finally throws while primary exception is in flight (BIP028-D6)

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.IOException
def info = try (
    try (
        throw java.io.IOException("primary")
    ) finally (
        throw java.lang.IllegalStateException("secondary")
    )
) catch e: java.io.IOException (
    def sup = e.getSuppressed()
    "" + e.getMessage() + "|" + sup.size() + "|" + sup.get(0).getMessage()
)
assert(info == "primary|1|secondary")
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:22:9
   |
22 |         throw java.lang.IllegalStateException("secondary")
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## Self-suppression guard: rethrowing the exact same Throwable in finally does not crash

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.IOException
def err = java.io.IOException("same")
def count = try (
    try (
        throw err
    ) finally (
        throw err
    )
) catch e: java.io.IOException (
    e.getSuppressed().size()
)
assert(count == 0)
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:23:9
   |
23 |         throw err
   |         ^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## Finally throwing on normal exit propagates normally (no primary in flight)

```babble
# skip interpreter-lean: unsupported: member getMessage of exception
# skip wasm: not portable: java.lang.Integer.parseInt
def msg = try (
    try (
        42
    ) finally (
        throw exception("cleanup-fail")
    )
    "ok"
) catch e: exception (
    e.getMessage()
)
assert(msg == "cleanup-fail")
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:22:9
   |
22 |         throw exception("cleanup-fail")
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'

warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:24:5
   |
24 |     "ok"
   |     ^^^^ never executed
```

## Nested fn or inner loop inside finally may return / break locally

```babble
# skip wasm: not portable: java.lang.Integer.parseInt
def f = fn (): int -> (
    var s = 0
    try (
        1
    ) finally (
        def h = fn (): int -> (return 5)
        s += h()
        var k = 0
        while k < 10 do (
            k += 1
            if k == 3 then (break)
        )
        s += k
    )
    s
)
assert(f() == 8)
```

## BIP024: tail call in catch without finally runs in O(1) stack

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
# skip wasm: not portable: java.lang.Integer.parseInt
def loop = fn (n: int): int -> (
    if n <= 0 then (0)
    else (
        try (
            throw NotFound("step")
        ) catch: NotFound (
            recurse(n - 1)
        )
    )
)
assert(loop(5000) == 0)
```

## Catch clause throwing while finally also throws attaches secondary to catch's primary

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.IOException
def info = try (
    try (
        throw ParseError(1, "p")
    ) catch: ParseError (
        throw java.io.IOException("from-catch")
    ) finally (
        throw java.lang.IllegalStateException("from-fin")
    )
) catch e: java.io.IOException (
    "" + e.getMessage() + "|" + e.getSuppressed().get(0).getMessage()
)
assert(info == "from-catch|from-fin")
```

```diagnostic
warning[W0015]: Throwing an exception from a 'finally' block discards any active exception from the 'try' block
  --> <input>:24:9
   |
24 |         throw java.lang.IllegalStateException("from-fin")
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ abrupt 'throw' inside 'finally'
```

## Error: Cannot return from a finally block

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (): int -> (
    try (1) finally (return 2)
)
```

```diagnostic
error[E0104]: Cannot return from a finally block
  --> <input>:19:22
   |
19 |     try (1) finally (return 2)
   |                      ^^^^^^^^
```

## Error: Cannot break out of a finally block

```babble
# skip interpreter-lean: expects a front-end error
while true do (
    try (1) finally (break)
)
```

```diagnostic
error[E0104]: Cannot break out of a finally block
  --> <input>:19:22
   |
19 |     try (1) finally (break)
   |                      ^^^^^
```

## Error: Cannot continue out of a finally block

```babble
# skip interpreter-lean: expects a front-end error
while true do (
    try (1) finally (continue)
)
```

```diagnostic
error[E0104]: Cannot continue out of a finally block
  --> <input>:19:22
   |
19 |     try (1) finally (continue)
   |                      ^^^^^^^^
```

## Error: Cannot assign to catch parameter: e

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch e: java.lang.NumberFormatException (
    e = java.lang.NumberFormatException("y")
)
```

```diagnostic
error[E0220]: Cannot assign to catch parameter: e
  --> <input>:19:5
   |
19 |     e = java.lang.NumberFormatException("y")
   |     ^
```

## Error: Type error: cannot throw int

```babble
# skip interpreter-lean: expects a front-end error
throw 42
```

```diagnostic
error[E0231]: Type error: cannot throw int
  --> <input>:18:7
   |
18 | throw 42
   |       ^^
```

## Error: Type error: cannot throw string

```babble
# skip interpreter-lean: expects a front-end error
throw "boom"
```

```diagnostic
error[E0231]: Type error: cannot throw string
  --> <input>:18:7
   |
18 | throw "boom"
   |       ^^^^^^
```

## Error: Type error: cannot throw ParseError?

```babble
# skip interpreter-lean: expects a front-end error
def x: ParseError? = null
throw x
```

```diagnostic
error[E0231]: Type error: cannot throw ParseError?
  --> <input>:19:7
   |
19 | throw x
   |       ^
```

## Error: Type error: cannot throw any

```babble
# skip interpreter-lean: expects a front-end error
def x: any = 42
throw x
```

```diagnostic
error[E0231]: Type error: cannot throw any
  --> <input>:19:7
   |
19 | throw x
   |       ^
```

## Error: Type error: java.lang.StringBuilder is not a Throwable

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch e: java.lang.StringBuilder (0)
```

```diagnostic
error[E0230]: Type error: java.lang.StringBuilder is not a Throwable
  --> <input>:18:27
   |
18 | try (parse("x")) catch e: java.lang.StringBuilder (0)
   |                           ^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Cannot catch non-exception type: int

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch e: int (0)
```

```diagnostic
error[E0231]: Cannot catch non-exception type: int
  --> <input>:18:27
   |
18 | try (parse("x")) catch e: int (0)
   |                           ^^^
```

## Error: Cannot catch nullable type: java.lang.Exception?

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch e: java.lang.Exception? (0)
```

```diagnostic
error[E0212]: Cannot catch nullable type: java.lang.Exception?
  --> <input>:18:27
   |
18 | try (parse("x")) catch e: java.lang.Exception? (0)
   |                           ^^^^^^^^^^^^^^^^^^^^
```

## Error: Cannot catch 'frozen' type: frozen ParseError

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch e: shared ParseError (0)
```

```diagnostic
error[E0312]: Cannot catch capability-qualified type: sharedParseError
  --> <input>:18:27
   |
18 | try (parse("x")) catch e: shared ParseError (0)
   |                           ^^^^^^^^^^^^^^^^^
```

## Error: Cannot catch erased type arguments: use Box

```babble
# skip interpreter-lean: expects a front-end error
def Box of T = record (v: T)
try (parse("x")) catch e: Box of int (0)
```

```diagnostic
error[E0220]: Cannot catch erased type arguments: use Box
  --> <input>:19:27
   |
19 | try (parse("x")) catch e: Box of int (0)
   |                           ^^^^^^^^^^
```

## Error: Cannot catch type parameter: T

```babble
# skip interpreter-lean: expects a front-end error
def f of T = fn io (x: T): int -> (
    try (parse("x")) catch e: T (0)
)
```

```diagnostic
error[E0220]: Cannot catch type parameter: T
  --> <input>:19:31
   |
19 |     try (parse("x")) catch e: T (0)
   |                               ^
```

## Error: Redundant catch type: java.io.IOException is already a subtype of ja...

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch e: java.lang.Exception | java.io.IOException (0)
```

```diagnostic
error[E0230]: Redundant catch type: java.io.IOException is already a subtype of java.lang.Exception
  --> <input>:18:27
   |
18 | try (parse("x")) catch e: java.lang.Exception | java.io.IOException (0)
   |                           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unreachable catch clause: java.lang.NumberFormatException is already...

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch: java.lang.Exception (1) catch: java.lang.NumberFormatException (2)
```

```diagnostic
error[E0411]: Unreachable catch clause: java.lang.NumberFormatException is already caught by java.lang.Exception
  --> <input>:18:49
   |
18 | try (parse("x")) catch: java.lang.Exception (1) catch: java.lang.NumberFormatException (2)
   |                                                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unreachable catch clause: ParseError is already caught by AppError

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch: AppError (1) catch: ParseError (2)
```

```diagnostic
error[E0411]: Unreachable catch clause: ParseError is already caught by AppError
  --> <input>:18:38
   |
18 | try (parse("x")) catch: AppError (1) catch: ParseError (2)
   |                                      ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unreachable catch clause: ParseError is already caught by earlier catch

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch (1) catch: ParseError (2)
```

```diagnostic
error[E0411]: Unreachable catch clause: ParseError is already caught by earlier catch
  --> <input>:18:28
   |
18 | try (parse("x")) catch (1) catch: ParseError (2)
   |                            ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unreachable catch clause: catch-all is already caught by java.lang.T...

```babble
# skip interpreter-lean: expects a front-end error
try (parse("x")) catch: java.lang.Throwable (1) catch (2)
```

```diagnostic
error[E0411]: Unreachable catch clause: catch-all is already caught by java.lang.Throwable
  --> <input>:18:49
   |
18 | try (parse("x")) catch: java.lang.Throwable (1) catch (2)
   |                                                 ^^^^^^^^^
```

## Error: Type error: expected int, got string

```babble
# skip interpreter-lean: expects a front-end error
def x: int = try (parse("1")) catch ("bad")
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:18:37
   |
18 | def x: int = try (parse("1")) catch ("bad")
   |                                     ^^^^^^^
```

## A catch that does not match lets the exception escape, after the finally block

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
# skip wasm: not portable: java.lang.Integer.parseInt
def ErrA = record (v: int)
def ErrB = record (v: int)
def f = fn io (x: int): int -> (
    try ( if x > 0 then ( throw ErrB(x) ); 0 ) catch e: ErrA ( e.v ) finally ( println("finally") )
)
def g = fn io (): int -> (
    try ( f(2) ) catch e: ErrB ( e.v * 10 )
)
println(g())
```

```stdout
finally
20
```

## An uncaught plain Java Throwable

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Throwable
throw java.lang.Throwable("boom")
```

```error
java.lang.Throwable: boom
```
