# Runtime error codes, local variable table coverage, and stack frame edge cases

References: BIP062 (E0601-E0610 runtime diagnostics, JvmLocalVarEmitter primitive/generic/scoped locals, InterpreterFrames and BabbleStackTrace edge cases)

```skip
interpreter-lean: expects a compile-time diagnostic; unsupported: char literal; unsupported: non-null assertion '!'; unsupported: 'int'...
```

## Primitive and generic local variables at -O0

```babble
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
def scoped = fn (f: bool): int -> (
    var a = 0
    if f then ( def v = 10; a = v ) else ( def v = "alt"; a = v.length() )
    try (
        def k = a + 1
        if not f then ( throw exception("ab") )
        a = k
    ) catch e: exception then (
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
def s: string? = null
s!
```

```diagnostic
# diagnostic regex
error\[E0602\]:.*
```

## Runtime E0603 index out of bounds diagnostic

```babble
def xs = list(1, 2, 3)
xs.get(9)
```

```diagnostic
# diagnostic regex
error\[E0603\]:.*
```

## Runtime E0603 negative array size diagnostic

```babble
def n = -3
def a = array of int (n)
```

```diagnostic
# diagnostic regex
error\[E0603\]:.*
```

## Runtime E0604 failed cast diagnostic

```babble
def v: any = "nope"
v as int
```

```diagnostic
# diagnostic regex
error\[E0604\]:.*
```

## Runtime E0605 assertion failure diagnostic

```babble
assert(1 == 2)
```

```diagnostic
# diagnostic regex
error\[E0605\]:.*
```

## Runtime E0606 uncaught record throw diagnostic

```babble
def Boom = record (msg: string) ()
throw Boom("kaboom")
```

```diagnostic
# diagnostic regex
error\[E0606\]:.*kaboom.*
```

## Runtime E0607 invalid range step diagnostic

```babble
(1..5).step(0)
```

```diagnostic
# diagnostic regex
error\[E0607\]:.*
```

## Runtime E0609 dynamic import failure diagnostic

```babble
;; skip wasm, native: not portable: dynamic import
def name = "missing_" + "mod.ba"
import(name)
```

```error
Cannot import missing_mod.ba: no such module
```

## Anonymous top-level lambda stack frame

```babble
(fn (n: int): int -> ( 10 // n ))(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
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

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at run.<fn> (<input>:3)
at Box.run (<input>:3)
at <module> (<input>:6)
```

## Static class method stack frame

```babble
def Util = class () () static (
    def fail = fn (n: int): int -> ( 10 // n )
)
Util.fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at Util.fail (<input>:2)
at <module> (<input>:4)
```

## Named and anonymous object methods keep their binding name on the stack

```babble
def nothing = object (
    def fail = fn (n: int): int -> ( 10 // n )
)
nothing.fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at nothing.fail (<input>:2)
at <module> (<input>:4)
```

## Anonymous object method uses object on the stack

```babble
(object ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at object.fail (<input>:1)
at <module> (<input>:1)
```

## Named object init stack frame

```babble
def nothing = object (
    init (
        var z = 1
        z -= 1
        10 // z
    )
)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at nothing.init (<input>:5)
at <module> (<input>:1)
```

## Anonymous object init stack frame

```babble
object (
    init (
        var z = 1
        z -= 1
        10 // z
    )
)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at object.init (<input>:5)
at <module> (<input>:1)
```

## Static interface method stack frame

```babble
def Iface = interface () static (
    def fail = fn (n: int): int -> ( 10 // n )
)
Iface.fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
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

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at E.fail (<input>:4)
at <module> (<input>:6)
```

## Anonymous record static method stack frame

```babble
(record () () static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at record.fail (<input>:1)
at <module> (<input>:1)
```

## Anonymous class static method stack frame

```babble
(class () () static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at class.fail (<input>:1)
at <module> (<input>:1)
```

## Anonymous interface static method stack frame

```babble
(interface () static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at interface.fail (<input>:1)
at <module> (<input>:1)
```

## Anonymous enum static method stack frame

```babble
(enum ( def A ) static ( def fail = fn (n: int): int -> ( 10 // n ) )).fail(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at enum.fail (<input>:1)
at <module> (<input>:1)
```

## Qualified sibling call inside static block keeps both owner frames

```babble
def Util = class () () static (
    def fail = fn (n: int): int -> ( 10 // n )
    def wrap = fn (n: int): int -> ( Util.fail(n) )
)
Util.wrap(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at Util.fail (<input>:2)
at Util.wrap (<input>:3)
at <module> (<input>:5)
```

## First-class static method value keeps owner frame

```babble
def Util = class () () static (
    def fail = fn (n: int): int -> ( 10 // n )
)
def f: fn (int): int = Util.fail
f(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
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

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at both (<input>:1)
at <module> (<input>:2)
```

## Floor modulo by zero preserves stack-trace parity

```babble
def rem = fn (n: int): int -> ( 10 mod n )
rem(0)
```

```diagnostic
# diagnostic regex
error\[E0601\]:.*
```

```stacktrace
at rem (<input>:1)
at <module> (<input>:2)
```

## Java interop exception preserves E0607 code

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.lang.Integer.parseInt
def parse = fn io (s: string): int -> ( java.lang.Integer.parseInt(s) )
parse("abc")
```

```diagnostic
# diagnostic regex
error\[E0607\]:.*NumberFormatException.*
```

## Java interop IllegalStateException yields E0608 code

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.ArrayList
def fail = fn io (): null -> (
    def it = java.util.ArrayList of int ().iterator()
    it.remove()
    null
)
fail()
```

```diagnostic
# diagnostic regex
error\[E0608\]:.*IllegalStateException.*
```

## ArrayStoreException yields E0604 code

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.lang.System.arraycopy
def badStore = fn io (): null -> (
    def src = array of int (1)
    def dst = array of string? (1)
    java.lang.System.arraycopy(src, 0, dst, 0, 1)
    null
)
badStore()
```

```diagnostic
# diagnostic regex
error\[E0604\]:.*
```
