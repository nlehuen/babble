# Runtime error codes, local variable table coverage, and stack frame edge cases

References: BIP062 (E0601-E0610 runtime diagnostics, JvmLocalVarEmitter primitive/generic/scoped locals, InterpreterFrames and BabbleStackTrace edge cases)

## Primitive and generic local variables at -O0

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
def prims = fn (): string -> (
    def b: byte = byte(1)
    def s: short = short(2)
    def c: char = 'A'
    def i: int = 3
    def l: long = 4L
    def f: float = 1.5f
    def d: double = 2.5
    def xs: list of int = list(i, int(b) + int(s))
    string(c) + ":" + string(xs.get(0) + int(l) + int(f + d))
)
println(prims())
```

```stdout
A:11
```

## Shadowed sibling scopes and try/catch local variables at -O0

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
def scoped = fn (f: bool): int -> (
    var a = 0
    if f then ( def v = 10; a = v ) else ( def v = "alt"; a = v.length() )
    try (
        def k = a + 1
        if not f then ( throw exception("ab") )
        a = k
    ) catch e: exception (
        def m = e.getMessage()!
        a = m.length()
    )
    a
)
println(scoped(true), ",", scoped(false))
```

```stdout
11,2
```

## Wide double and long sibling slot reuse at -O0

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
def wideReuse = fn (f: bool): int -> (
    var a = 0
    if f then (
        def d: double = 1.5
        def l: long = 2L
        a = int(d) + int(l)
    ) else (
        def n1: int = 3
        def n2: int = 4
        def n3: int = 5
        a = n1 + n2 + n3
    )
    a
)
println(wideReuse(true), ",", wideReuse(false))
```

```stdout
3,12
```

## Runtime E0602 null unwrap diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
def s: string? = null
s!
```

```diagnostic
error[E0602]: Type error: expected string, got null
  --> <input>:2:1
   |
 2 | s!
   | ^^ null dereference
```

## Runtime E0603 index out of bounds diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
def xs = list(1, 2, 3)
xs.get(9)
```

```diagnostic
error[E0603]: java.lang.IndexOutOfBoundsException: Index 9 out of bounds for length 3
  --> <input>:2:1
   |
 2 | xs.get(9)
   | ^^^^^^^^^ index out of bounds
```

## Runtime E0604 failed cast diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
def v: any = "nope"
v as int
```

```diagnostic
error[E0604]: Type error: expected int, got string
  --> <input>:2:1
   |
 2 | v as int
   | ^^^^^^^^ runtime cast failed
```

## Runtime E0605 assertion failure diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
assert(1 == 2)
```

```diagnostic
error[E0605]: Assertion failed at line 1: 1==2
  --> <input>:1:1
   |
 1 | assert(1 == 2)
   | ^^^^^^^^^^^^^^ assertion failed here
```

## Runtime E0606 uncaught record throw diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
def Boom = record (msg: string)
throw Boom("kaboom")
```

```diagnostic
error[E0606]: Boom(msg: kaboom)
  --> <input>:2:1
   |
 2 | throw Boom("kaboom")
   | ^^^^^^^^^^^^^^^^^^^^ thrown here
```

## Runtime E0607 invalid range step diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
(1..5).step(0)
```

```diagnostic
error[E0607]: Range step must be positive: 0
  --> <input>:1:1
   |
 1 | (1..5).step(0)
   | ^^^^^^^^^^^^^^ runtime arithmetic error
```

## Runtime E0609 dynamic import failure diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
# skip wasm: not portable: dynamic import
def name = "missing_" + "mod.ba"
import(name)
```

```diagnostic
error[E0609]: Cannot import missing_mod.ba: no such module
  --> <input>:2:1
   |
 2 | import(name)
   | ^^^^^^^^^^^^ module import failed here
```

## Anonymous top-level lambda stack frame

```babble
(fn (n: int): int -> ( 10 // n ))(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at <fn at <input>:1> (<input>:1)
at <module> (<input>:1)
```

## Nested anonymous lambda inside class method stack frame

```babble
def Box = class (def v: int) (
    def run = fn (): int -> (
        (fn (): int -> ( 10 // this.v ))()
    )
)
Box(0).run()
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at run.<fn> (<input>:3)
at Box.run (<input>:3)
at <module> (<input>:6)
```

## Static class method stack frame

```babble
def Util = class () static (
    def fail = fn (n: int): int -> ( 10 // n )
)
Util.fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Util.fail (<input>:2)
at <module> (<input>:4)
```

## Named class methods keep their binding name on the stack

```babble
def Nothing = class () (
    def fail = fn (n: int): int -> ( 10 // n )
)
Nothing().fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Nothing.fail (<input>:2)
at <module> (<input>:4)
```

## Anonymous class method uses class on the stack

```babble
((class () ( def fail = fn (n: int): int -> ( 10 // n ) ))()).fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at class.fail (<input>:1)
at <module> (<input>:1)
```

## Named class init stack frame

```babble
def Nothing = class () (
    init (
        var z = 1
        z -= 1
        10 // z
    )
)
Nothing()
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Nothing.init (<input>:5)
at <module> (<input>:8)
```

## Anonymous class init stack frame

```babble
(class () (
    init (
        var z = 1
        z -= 1
        10 // z
    )
))()
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at class.init (<input>:5)
at <module> (<input>:1)
```

## Static interface method stack frame

```babble
def Iface = interface () static (
    def fail = fn (n: int): int -> ( 10 // n )
)
Iface.fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Iface.fail (<input>:2)
at <module> (<input>:4)
```

## Static enum method stack frame

```babble
def E = enum (
    def A
) static (
    def fail = fn (n: int): int -> ( 10 // n )
)
E.fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at E.fail (<input>:4)
at <module> (<input>:6)
```

## Anonymous record static method stack frame

```babble
(record () static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at record.fail (<input>:1)
at <module> (<input>:1)
```

## Anonymous class static method stack frame

```babble
(class () static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at class.fail (<input>:1)
at <module> (<input>:1)
```

## Anonymous interface static method stack frame

```babble
(interface () static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at interface.fail (<input>:1)
at <module> (<input>:1)
```

## Anonymous enum static method stack frame

```babble
(enum ( def A ) static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at enum.fail (<input>:1)
at <module> (<input>:1)
```

## Qualified sibling call inside static block keeps both owner frames

```babble
def Util = class () static (
    def fail = fn (n: int): int -> ( 10 // n )
    def wrap = fn (n: int): int -> ( Util.fail(n) )
)
Util.wrap(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Util.fail (<input>:2)
at Util.wrap (<input>:3)
at <module> (<input>:5)
```

## First-class static method value keeps owner frame

```babble
def Util = class () static (
    def fail = fn (n: int): int -> ( 10 // n )
)
def f: fn (int): int = Util.fail
f(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at Util.fail (<input>:2)
at <module> (<input>:5)
```

## Multiple throw sites on the same line maintain exact parity

```babble
def both = fn (a: int, b: int): int -> ( (10 // a) + (10 // b) )
both(1, 0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at both (<input>:1)
at <module> (<input>:2)
```

## Floor modulo by zero preserves stack-trace parity

```babble
def rem = fn (n: int): int -> ( 10 % n )
rem(0)
```

```error
java.lang.ArithmeticException: / by zero
```

```stacktrace
at rem (<input>:1)
at <module> (<input>:2)
```

## Java interop exception preserves E0607 code

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
# skip wasm: not portable: java.lang.Integer.parseInt
def parse = fn io (s: string): int -> ( java.lang.Integer.parseInt(s) )
parse("abc")
```

```diagnostic
error[E0607]: java.lang.NumberFormatException: For input string: "abc"
  --> <input>:1:41
   |
 1 | def parse = fn io (s: string): int -> ( java.lang.Integer.parseInt(s) )
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ runtime arithmetic error
```

## Java interop IllegalStateException yields E0608 code

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
# skip wasm: not portable: java.util.ArrayList
def fail = fn io (): null -> (
    def it = java.util.ArrayList of int ().iterator()
    it.remove()
    null
)
fail()
```

```diagnostic
error[E0608]: java.lang.IllegalStateException
  --> <input>:3:5
   |
 3 |     it.remove()
   |     ^^^^^^^^^^^ Java exception raised here
```

## ArrayStoreException yields E0604 code

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
# skip wasm: not portable: java.lang.System.arraycopy
def badStore = fn io (): null -> (
    def src = array of int (1)
    def dst = array of string? (1)
    java.lang.System.arraycopy(src, 0, dst, 0, 1)
    null
)
badStore()
```

```diagnostic
error[E0604]: java.lang.ArrayStoreException: arraycopy: type mismatch: can not copy int[] into object array[]
  --> <input>:4:5
   |
 4 |     java.lang.System.arraycopy(src, 0, dst, 0, 1)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ runtime cast failed
```
