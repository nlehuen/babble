The Babble Language
===================

[![Build & Test](https://github.com/nlehuen/babble/actions/workflows/maven.yml/badge.svg)](https://github.com/nlehuen/babble/actions/workflows/maven.yml)
[![CodeQL](https://github.com/nlehuen/babble/actions/workflows/codeql-analysis.yml/badge.svg)](https://github.com/nlehuen/babble/actions/workflows/codeql-analysis.yml)

> **AI use disclosure**
>
> This project started on 2013-12-06 and was manually authored by a real, meat-made human up to 2022-05-25. Starting on 2026-07-16 and commit `c8afb703272cf5375675cb5838927a5762667ae3`, [nlehuen](https://github.com/nlehuen) began using a mix of open-source and commercial AI models from different providers.
>
> Initially [nlehuen](https://github.com/nlehuen) mainly used [Claude Code](https://claude.ai/code) but lately largely transitioned to using [Antigravity](https://antigravity.google/) and the Google Gemini family of models. [nlehuen](https://github.com/nlehuen) works at Google, but the entirety of this project has been done on personal time, using personal resources (i.e. personal funding of Claude + Antigravity access).
>
> [!CAUTION]
> This language is in development and subject to breaking changes at any point in time. Also, **the optimizer likely has bugs** which may cause undefined behavior in obscure cases (look for commits and pull requests referring to BIP032 for examples).

Babble is a toy language running on top of the Java Virtual Machine. Its objectives are:

* to teach myself ([nlehuen](https://github.com/nlehuen)) about parsing, interpreting and compiling a simple programming language.
* to build a simple programming language that in turn can be used to teach programming to beginners.

Scripts run either in a tree-walking interpreter, or compiled to JVM bytecode. Both modes
give the same results, and the whole test suite runs in both.

Get started
-----------

Babble needs Java 25 or later, and Maven. Build the jar (`-DskipTests` skips the test suite),
then start the interactive mode to try things out:

```
$ mvn package -DskipTests
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar
Babble. :help for help, :quit to leave.
>> "Hello, " + "world"
"Hello, world"
```

`:help` lists the commands: `:type expr` shows the type of an expression, `:load file.ba` runs a
file as if it was typed, `:quit` (or Ctrl-D) leaves. The same jar runs scripts too:

```
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -O2                          # the interactive mode at -O0, -O1 (the default) or -O2
java -Dbabble.mode=interpret -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar      # in the interpreter instead of the compiler
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar script.ba [arguments...]     # runs a script
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -keep-alive script.ba        # runs it, then the interactive mode
```

*Interactive mode* and *Building and running* below have the details.

What does it look like ?
------------------------

```
# comments

#(
    multi-line
    comments
#)

def add = fn (a: int, b: int) -> ( #
    a + b                          # function literal
)                                  #

# explicit return type
def add2 = fn (a: int, b: int): int -> (
    a + b
)

# function as first-type objects
# closure support
def adder = fn (a: int): fn (b: int): int -> (
    return fn (b: int): int -> (
        a + b
    )
)

# loops (`def` bindings are immutable; use `var` when a binding is reassigned)
def fac2 = fn (var n: int): int -> (
    var result = 1
    while n > 1 do (
        # use ";" to put several statements on one line
        result = result * n; n = n - 1
    )
    return result
)

# recursion
def fac = fn (n: int): int -> (
    if n < 2 then (
        1
     ) else (
        n * recurse(n - 1)
     )
)

# a call of a function to itself in tail position is a loop: no stack overflow
def sumTo = fn (n: int, acc: int): int -> (
    if n == 0 then (acc) else (recurse(n - 1, acc + n))
)
sumTo(1_000_000, 0)

# code that can never end and cannot throw is an error, unless forever says it is intended
def spin = fn (n: int): int -> (forever (recurse(n + 1)))

# literally (...) keeps the -O1/-O2 optimizer out: the block is compiled as at -O0,
# and its value is opaque to the code around it (never folded, shared, hoisted or dropped)
def bench = fn (): int -> (literally (3 + 4) + 1)

# default values, including function literals
def apply = fn (a: int, f: fn (v: int): int = fn (v) -> (v)) -> ( f(a) )

# closures
def counter = fn () -> (
    var c = 0

    fn io () -> (
        c = c + 1
    )
)

def main = fn () -> (
    def local = "world !"

    # println is a native function
    println ("Hello, ", local)

    # positional parameters
    println("0+1=", add(0,1))
    # named parameters
    println("1+2=", add(a:1,b:2))
    # named parameters can have their order changed
    println("2+3=", add2(b:3,a:2))

    def result = adder(2)(2)

    return "ok:" + result + ":" + fac(5) + ":" + fac2(6)
)

# Assertions
assert (1 < 2, "Something is wrong")

assert (test1.apply(1) == 1, "apply is broken")
assert (test1.apply(1, fn (v) -> (v+1)) == 2, "apply is broken")

assert("ok:4:120:720" == main(), "Test failed")

# testing counter
def c = test1.counter()
assert(1 == c())
def c2 = test1.counter()
assert(2 == c())
assert(1 == c2())
assert(3 == c())

# using Java classes from Babble
def list: java.util.List of int = java.util.ArrayList()
list.add(3); list.add(1); list.add(2)
list.sort(fn (a, b) -> ( a - b ))  # a Babble function passed as a Comparator
assert(list.get(0) == 1)
```

A short tour
------------

### Everything is an expression

Blocks, `if` and `while` all have a value: a block is worth its last expression, `if`
without `else` is `null` when the test fails, and `while` is worth its last iteration. An
`else` is followed by a block, or by another `if`.

```
def sign = fn (n: int) -> ( if n > 0 then ( "positive" ) else if n < 0 then ( "negative" ) else ( "zero" ) )
assert(sign(-3) == "negative")

var i = 0
def last = while i < 3 do ( i = i + 1; i * 10 )
assert(last == 30)
```

### Strings

Plain `"..."` and raw `r"..."` strings are strictly single-line (`r"..."` treats backslashes
literally, so trailing backslashes like `r"C:\dir\"` work without escaping; `"..."` and `'...'`
support `\xHH` hex byte escapes and `\uXXXX` / `\u{1..10FFFF}` Unicode code point escapes). Multiline `"""..."""`
and raw multiline `r"""..."""` blocks require a line break after the opening delimiter and strip
incidental leading indentation at compile time anchored on the closing `"""` (Java JEP 378 rules,
rejecting mixed leading tabs and spaces and stripping trailing horizontal whitespace; `"""..."""`
also supports `\s` and `\<newline>`). See [BIP026](docs/design/03-in-progress/bip026_multiline-strings-and-string-templates.md).

```
def path = r"C:\Users\ada\"
def rocket = "\x42:\u{1F680}"
def query = """
    SELECT id, name
        FROM users \
    WHERE active = 1  \s
    """
def pattern = r"""
    ^\s*([a-zA-Z_]\w*)\s*=\s*"([^"]*)"\s*$
    """
```

### Numbers

Numbers cover `byte`, `short`, `int` (32 bits), `long` (64 bits, uppercase `L` suffix), `float` (`f` suffix), and `double`, with `0x` hexadecimal, `0b` binary, `0o` octal, IEEE-754 hex-float (`0x1.8p1f`), and `_` digit separators (`0xFD2F_B528`, `1_000_000`; leading zeros on decimal literals like `0755` are rejected in favor of `0o755`). `+`, `-` and `*` on two `int`s give an `int`, wrapping
on overflow; any other mix gives the wider numeric type. `/` always gives a `double`, even between two `int`s,
and dividing by zero gives an infinity or `NaN` rather than an error. Comparisons and `==` / `!=`
compare an `int` and a `double` by value. (On instances, these operators call methods: see
*Records* below.)

```
assert(7 / 2 == 3.5)
assert(4 / 2 == 2)              # 2.0, equal to 2
assert(1 / 0 == 1.0 / 0)        # Infinity
assert(2_147_483_647 + 1 == -2_147_483_648)
assert(0xFF == 255 and 0b1010_0101 == 165 and 0o755 == 493)
```

`int(x)` and `double(x)` convert: `int` truncates a `double` towards zero, and fails on one
out of the `int` range, an infinity or `NaN`; `double` widens an `int`. Both parse a string.
`//` and `%` perform floored integer division and modulo (`Math.floorDiv` and `Math.floorMod`
semantics, so `a == b * (a // b) + a % b` and `a % b` takes the divisor's sign) on integral
scalars (`byte`/`short`/`int` → `int`, `long` → `long`), and `//=` and `%=` are the compound assignments.

```
assert(int(2.7) == 2 and int(-2.7) == -2)
assert(7 // 2 == 3 and -7 // 2 == -4)
assert(10 % 3 == 1 and -1 % 5 == 4)
assert(int("42") + double("0.5") == 42.5)
```

Compound assignment applies an operator to a variable or a member: `x += v` is `x = x + v`,
and so are `-=`, `*=`, `/=`, `//=`, `%=`, `&=`, `|=`, `^=`, `<<=`, `>>=`, and `>>>=`. The target is read before `v` is evaluated, and the receiver of
`obj.x += v` is evaluated once. Its value is the value assigned, checked against the target's
declared type as any assignment's is: `var n: int = 1; n /= 2` is a type error.

```
var total = 0
var i = 0
while i < 4 do (
    i += 1
    total += i
)
assert(total == 10)
```

### Ranges

`lo..hi` (inclusive) and `lo..<hi` (half-open) create first-class immutable covariant `range of T`
values for any ordered type (`.contains(x)`, `.start()`, `.end()`, `.inclusive()`, `.isEmpty()`).
Discrete ranges (`byte`, `short`, `int`, `long`, `char`, and native `enum`s) are `Iterable` progressions supporting
`(lo..hi).step(k)` and `.reversed()`, and `for i in lo..hi` / `lo..<hi` / `(lo..<hi).step(k).reversed()`
compiles to an allocation-free counted primitive loop on both the JVM and WebAssembly 3.0
(see [BIP031](docs/design/04-implemented/bip031_ranges.md)). `x in c` and `x not in c` test membership in a
range, collection, map (its keys) or array, as the pattern `case in c` does
([BIP038](docs/design/04-implemented/bip038_pattern-matching.md) §4.7): `3L in 2..5` is a compile error, since a
`range of int` never holds a `long`.

```
var sum = 0
for i in 0..<10 do (
    sum += i
)
assert(sum == 45)
assert((3..<10).step(5).contains(8) and not (3..<10).step(5).contains(5))
assert((0.0..<1.0).contains(0.5) and ("alpha".."omega").contains("beta"))
assert(8 in (3..<10).step(5) and 5 not in (3..<10).step(5) and "k" in map(entry("k", 1)))
```

### Block scope

Blocks, `if` branches and `while` bodies are scopes. A name defined in a scope is visible
in the whole scope, but using it before its `def` has run is an error.

```
var total = 0
var i = 0
while i < 3 do (
    def square = i * i      # a new variable on every iteration
    total = total + square
    i = i + 1
)
assert(total == 5)
```

### Exception handling

`try`, `catch`, `finally`, and `throw` are expressions. `catch` uses Babble's union types `A | B` for multi-catch, omits the variable name when unused (`catch: T (...)`), and provides an untyped non-`Error` catch-all (`catch e (...)` or `catch (...)`). Any Java `Throwable`, Babble's core `exception` type (`BabbleException`), or any custom Babble class/record/interface value may be thrown and caught; `finally` runs on every exit and attaches secondary exceptions with `addSuppressed`.

```
def ParseError = record (line: int, message: string)

def parsePort = fn io nothrow (text: string): int -> (
    try (
        def n = java.lang.Integer.parseInt(text)
        if n < 1 or n > 65535 then (
            throw exception("port out of range: " + text)
        )
        n
    ) catch: java.lang.NumberFormatException | exception (
        8080
    ) catch (
        8080
    )
)
assert(parsePort("80") == 80 and parsePort("bad") == 8080)

def r = try (
    throw ParseError(4, "expected int")
) catch e: ParseError (
    "line " + e.line + ": " + e.message
) finally (
    # cleanup runs on normal exit, exception, return, break, or continue
)
assert(r == "line 4: expected int")
```

An exception is never lost, but when several operands of one expression throw, `-O2` may raise any
one of their exceptions: `a() + b()` may fail with the exception of `b()` if both calls are pure. An
operand that prints, writes or may run forever always keeps its place. Write `literally (a() + b())`
where the leftmost exception matters
([BIP096](docs/design/04-implemented/bip096_exception-aware-optimizations-and-nothrow-inference.md)).

### Classes

A class is an expression too. Its body is declarative (containing fields, methods, and optional
`init` constructor clauses), and members are always reached through `this` or a receiver: a bare
name is never a member. Header parameters define the primary constructor, and `init (...)` runs
constructor-local logic (initializing uninitialized `def`/`var` fields without storing temporaries
as fields). An empty header `class ()` can also define explicit or overloaded `[private] init
(params) -> (...)` constructors, and secondary constructors delegate via `this(...)` (see
[BIP040](docs/design/04-implemented/bip040_constructors.md)).

```
def Account = class (def owner: string, var balance = 0) (     # "def"/"var": the parameter is also a member
    private def history: java.util.List of int = java.util.ArrayList()        # private: only reachable as this.history

    init (
        assert(this.balance >= 0)
    )

    def deposit = fn mut (n: int) -> (
        this.history.add(n)
        this.balance += n
    )
    def operations = fn () -> ( this.history.size() )
)
static (
    def open = fn (owner: string) -> ( this(owner) )           # in a static block, this is the class
)

def a = Account.open("ann")
a.deposit(5); a.deposit(10)
assert(a.balance == 15 and a.operations() == 2)
assert(a is Account and classof(a) == Account)

# an anonymous class or record can be instantiated inline for a one-off instance
def origin = (record () (
    def x = 0
    def y = 0
))()
assert(origin.x == 0)
```

### Records

A record compares by value, prints its fields, and its members are read-only (a record without methods needs no trailing `()`). On any
instance, the arithmetic operators call methods: `a + b` is `a.plus(b)`, and `-`, `*`, `/`, `//`, `%`, and
unary `-` call `minus`, `times`, `div`, `floorDiv`, `mod`, and `neg`, and so do `+=`, `-=`, `*=`, `/=`, `//=`, and `%=`: `p += q`
is `p = p.plus(q)`. The left operand decides: `2 * p` is an error.

```
def Point = record (x: double, y: double) (
    def plus = fn (o: Point): Point -> ( Point(this.x + o.x, this.y + o.y) )
    def times = overload (
        fn (k: double): Point -> ( Point(this.x * k, this.y * k) ),
        fn (o: Point): Point -> ( Point(this.x * o.x, this.y * o.y) )
    )
)

assert(Point(1, 2).plus(Point(3, 4)) == Point(4, 6))
assert(Point(1, 2) + Point(3, 4) * 2 == Point(7, 10))
assert(Point(2, 3) * Point(4, 5) == Point(8, 15))
assert(Point(1, 2) == Point(1.0, 2.0))        # ints widen to double
assert(same(Point(1, 2), Point(1, 2)))        # same() is value-based on records and ranges
assert("" + Point(1, 2) == "Point(x: 1.0, y: 2.0)")
```

### Enumerations

`enum` declares a closed, immutable nominal enumeration — either symbolic (`enum (...)`) or
value-backed (`enum of T (...)` for exact-equality `const shared` types, including heterogeneous
unions like `int | string` and immutable `record`s, excluding `float`/`double`). Constants expose
`.name`, `.ordinal`, `.value` (when value-backed), `.compareTo(other)`, and static `.values()`,
`.valueOf(name)`, and `.fromValue(v)`. Aliases (`def ALIAS = CANONICAL`) share the canonical
singleton, enums support methods, `implements`, `static (...)`, declaration-order comparison and
discrete `EnumRange` progressions (`E.A..E.B`, `.step(k)`, `.reversed()`, `for`), and exhaustive
`match` checking (compiled to real `java.lang.Enum` + `TABLESWITCH` on JVM and WasmGC singletons +
`br_table` on WebAssembly 3.0). See [BIP056](docs/design/04-implemented/bip056_enums.md).

```
def Status = enum of int | string (
    def PENDING = 0
    def OK = "ok"
    def FAILED = -1
    def SUCCESS = OK                        # alias of Status.OK
    def isDone = fn (): bool -> ( this != Status.PENDING )
)

assert(Status.SUCCESS == Status.OK and Status.OK.value == "ok")
assert(Status.fromValue(0) == Status.PENDING and Status.values().size() == 3)
def label = fn (s: Status): string -> (
    match s
    case Status.PENDING then ("wait")
    case Status.OK..Status.FAILED then (s.name)
)
assert(label(Status.OK) == "OK")
```

### Flagsets

`flagset of E` is a zero-allocation, strictly immutable (`const shared`, `Send & Sync`), nominally
typed bitmask value type over any Babble `enum` `E` with up to 64 canonical constants — mapping
symbolic enums to `1 << e.ordinal` and single-bit power-of-two `enum of int`/`long` enums directly
to `e.value`. Flagsets compile to a single unboxed `int` (`<= 32` bits) or `long` (`<= 64` bits) on
both JVM and WebAssembly 3.0, with type-inferred `flagset(...)` construction, set/bitwise operators
(`|`, `&`, `^`, `~`, plus `|=`, `&=`, `^=` on `var` bindings), `e in fs` / `e not in fs` membership,
zero-allocation `for e in fs` bit-scan loops, and `nothrow` wire-format bridging (`fs.bits`,
`(flagset of E).fromBits(raw): (flagset of E)?`, and `(flagset of E).fromBitsTruncating(raw)`).
See [BIP082](docs/design/04-implemented/bip082_type-safe-unboxed-flagsets.md).

```
def Perm = enum (
    def READ
    def WRITE
    def EXEC
)

var mode = flagset(Perm.READ, Perm.WRITE)
mode |= Perm.EXEC
assert(Perm.WRITE in mode and mode.size() == 3)
def parsed = (flagset of Perm).fromBits(0b101) otherwise (flagset of Perm ())
assert(Perm.READ in parsed and Perm.EXEC in parsed and Perm.WRITE not in parsed)
```

### Variadic parameters, spread and overloads

A rest parameter `xs: T...` accepts any number of `T` arguments (or a spread `...seq` from any
`Iterable`, `list` or `array`) and is an `Iterable of T` inside the body. The arguments are lent to the
call, as for any parameter: write `xs: shared T...` to store them. Parameters after a
rest or a bare `...` are keyword-only. Closed overload sets `overload (f, g, ...)` group
several typed signatures under one name — rejecting any possible ambiguity where the set is
built, resolving statically to the most specific alternative, and splitting union arguments by
runtime class (see [BIP021](docs/design/04-implemented/bip021_optional-variadic-overloaded-arguments.md)):

```
def join = fn (parts: string..., sep: string = ", "): string -> (
    def sb = java.lang.StringBuilder()
    for p in parts do ( if sb.length() > 0 then ( sb.append(sep) ); sb.append(p) )
    sb.toString()
)
assert(join("a", "b", "c") == "a, b, c")
assert(join(...list("x", "y"), sep: " / ") == "x / y")

def show = overload (
    fn (n: int): string -> ( "int:" + n ),
    fn (s: string): string -> ( "string:" + s )
)
def showAny = fn (x: int | string): string -> ( show(x) )
assert(show(42) == "int:42" and showAny("hi") == "string:hi")
```

### Interfaces

There is no class inheritance: classes reuse behaviour by implementing interfaces, which
declare required members and may provide default methods. An override can call the default
it replaces with `super`.

```
def Shape = interface (
    def area: fn (): double                                # required
    def describe = fn () -> ( "area " + this.area() )        # a default method
)

def Square = class (def side: int) implements Shape (
    def area = fn (): double -> ( this.side * this.side )
)

def Circle = class (def r: int) implements Shape (
    def area = fn (): double -> ( 3 * this.r * this.r )
    def describe = fn () -> ( "round, " + super.describe() )
)

assert(Square(2).describe() == "area 4.0")
assert(Circle(1).describe() == "round, area 3.0")
assert(Square(2) is Shape)
```

A class that forgets a required member, or that inherits two different defaults with the
same name, is rejected before the script runs.

Prefixing an interface with `sealed` closes its subtypes to the declaring module (same-module
`record`, `class`, `enum`, and nested `sealed interface` variants), enabling exhaustive `match`
without a catch-all `else`, flow-sensitive subtraction, and automatic deep immutability / `Sync`
when every variant is immutable (`BIP099`):

```
def Expr = sealed interface ()
def Num = record (value: int) implements Expr
def Add = record (left: Expr, right: Expr) implements Expr

def eval = fn (e: Expr): int -> (
    match e
    case is Num(def v) then (v)
    case is Add(def l, def r) then (eval(l) + eval(r))
)
assert(eval(Add(Num(10), Num(32))) == 42)
```

The six core collection types — `list of E`, `set of E`, `sortedset of E`, `map of (K, V)`,
`sortedmap of (K, V)`, and `entry of (K, V)` — are also open interfaces across JVM and WebAssembly
(`BIP106`, while `array`, `slice`, `tensor`, `tuple`, `flagset`, `range`, `exception`, and scalars
remain closed): any `record`, `class`, `enum`, or sub-`interface` can implement them, omitting the
change methods produces a statically checked read-only implementation (`E0312` on `mut` bindings or
calls), and `==`, `hashCode`, and `toString` compare and format symmetrically by contents:

```
def Squares = record (n: int) implements list of int (
    def size = fn (): int -> (this.n)
    def get = fn (i: int): int -> (i * i)
)
assert(Squares(4) == list(0, 1, 4, 9) and 4 in Squares(4) and Squares(4).at(3) == 9)
```

### Java interop

Java packages are reachable from `java` and `javax`, and any other one through
`import("org")`. Java objects have their public methods and fields, whether Babble constructed
them or a Java call returned them, and Java classes their public static fields. Babble functions
convert to Java functional interfaces, and Babble classes can implement Java interfaces. A class
that implements `java.util.List`, `Set`, `Map` or `Map.Entry` is compared by contents, like the
built-in collections, and must satisfy the `Send` and `Sync` markers declared on the interface.

```
def cores = java.lang.Runtime.getRuntime().availableProcessors()
def circle = 2 * java.lang.Math.PI
def point = java.awt.Point(1, 2)
point.x = point.x + 10

def list: java.util.List of int = java.util.ArrayList()
list.add(3); list.add(1); list.add(2)
list.removeIf(fn (v) -> ( v > 2 ))          # a Predicate
assert(list.size() == 2)

def Countdown = class (private var n: int) implements java.util.Iterator of int (
    def hasNext = fn () -> ( this.n > 0 )
    def next = fn mut () -> ( this.n = this.n - 1; this.n + 1 )
)
def seen: java.util.List of int = java.util.ArrayList()
Countdown(3).forEachRemaining(fn (v) -> ( seen.add(v) ))   # a Java default method
assert(seen.toString() == "[3, 2, 1]")

def Money = record (cents: int) implements java.lang.Comparable of Money (
    def compareTo = fn (o: Money): int -> ( this.cents - o.cents )
)
def wallet: java.util.List of Money = java.util.ArrayList()
wallet.add(Money(500)); wallet.add(Money(20))
java.util.Collections.sort(wallet)                 # Java calls Money.compareTo
assert(wallet.get(0) == Money(20))

# Java varargs methods are resolved directly (BIP021-I2)
assert(java.lang.String.format("%s=%d", "n", 7) == "n=7")
assert(java.util.Arrays.asList("a", "b").size() == 2)
```

### Modules

A file is a module: `export` marks the definitions it shares, and `import("file.ba")` runs
the file and gives its exports. The path is relative to the importing file.

```
# shapes.ba
def pi = 3.14159                                   # not exported: private to this file
export def Shape = interface (
    def area: fn (): double
)
export def Circle = class (def r: double) implements Shape (
    def area = fn () -> ( pi * this.r * this.r )
)
export def unit = Circle(1)
```

```
# main.ba
def shapes = import("shapes.ba")
def Circle = shapes.Circle                         # a local name for an export

assert(Circle(2).area() > shapes.unit.area())
assert(same(import("shapes.ba"), shapes))          # a file runs once, however often it is imported
```

A module has its own top-level names: it sees neither the names of the scripts importing it
nor those of other modules, and only its exports can be read from outside, where they are
read-only. Files may import each other, as long as none reads an export of another before its
definition has run.

When the path is a string literal, the import is static: the file is read when the importing
script is compiled, so a missing or broken file, or a missing export, is reported before anything
runs, and classes can implement the interfaces it exports:

```
# square.ba
def shapes = import("shapes.ba")
export def Square = class (def side: double) implements shapes.Shape (
    def area = fn () -> ( this.side * this.side )
)
```

An engine compiles each file once, until it or a file it imports changes. The type checker
sees the types of what modules export: `def c: shapes.Circle = shapes.Circle(2)` checks the
constructor's arguments and the annotation, and the annotation is also checked at
runtime.

### Types

Function and class parameters are inferred from their calls when every call is visible
(non-exported, non-escaping functions, classes, and non-interface methods), or from a default
value or expected function type; exported, escaping, interface, and uncalled definitions need
parameter type annotations. Bindings, members and function results are inferred from their values
and assignments (including widening `int` to `double`), and every expression is checked before
the script runs:

```
def area = fn (w, h) -> ( w * h )
area(2, 3)      # infers w: int, h: int
area(2, "3")    # Error: Type error: expected int, got string ... at line number 3, column 9
area(2)         # Error: Missing parameter: h ...
```

`any` is the sound non-null top type for values whose static type is unknown (such as Java `Object`
returns like `list.get(0)` or script bindings), with `any?` as its nullable counterpart (plain
types are non-nullable; `T?` is shorthand for `T | null`, `list? of T` / `Box? of T` marks a generic container itself nullable, and `A | B` forms a union type).
Nothing can be called, selected or computed on an `any`, `T?` or mixed union until it is
narrowed (with `is`, `!= null`, or truthiness) or checked at runtime with `as` — or navigated
with `?.`, which short-circuits to `null` when the receiver is `null`, and coalesced with
`otherwise`, which evaluates its left-hand side once and falls back to the right-hand side on
`null` (both are rejected at compile time when the left-hand side is provably non-null; `otherwise`
also emits a `W0004` warning when the left-hand side is statically `null`, see
[BIP081](docs/design/04-implemented/bip081_null-coalescing-otherwise-operator.md)):

```
def mapNum = activeGame?.currentMap otherwise launchCfg.mapNum
def id = fn (x: any?): any? -> ( x )
def half = fn (n: int): double -> ( n / 2 )
half(id("4") as int)   # Type error: expected int, got string, at line number 3
```

Since `T?` is `T | null`, the value `null` belongs to every nullable type: `null is T?` is
`true` and `null as T?` succeeds whatever `T` is, even an interface the declared class never
implements, while `null is T` is `false` and `null as T` fails. A cast is rejected statically
only when the two types share no value, and `null` is one they share once both are nullable:

```
def d: Disk? = null
d is Named?            # true
d as Named?            # null
d is Named             # false
def i: int? = null
i as string?           # null: int? and string? share null
i as string            # Type error: expected string, got int?, before running
```

Functions, classes and interfaces can also take type parameters with `of` — Babble never uses
square or angle brackets — with optional upper bounds `of (T: B)` (including F-bounds and
intersection bounds `of (T: A & B)`), generic function literals `fn of T`, and first-class
polymorphic function types (see [BIP021](docs/design/04-implemented/bip021_optional-variadic-overloaded-arguments.md));
type arguments are inferred at call sites:

```
def Box of T = class (def value: T) (
    def map of U = fn (f: fn (x: T): U): Box of U -> ( Box(f(this.value)) )
)
def label: Box of string = Box(21).map(fn (n) -> ( "v=" + n ))
def names: java.util.List of string = java.util.ArrayList()

def biggest of (T: java.lang.Comparable of T) = fn (a: T, b: T): T -> (
    if a.compareTo(b) > 0 then ( a ) else ( b )
)
def id = fn of T (t: T): T -> ( t )                  # fn of T (t : T) : T
def both = fn (f: fn of T (t: T): T): string -> ( "" + f(1) + f("a") )
assert(biggest(3, 7) == 7 and both(id) == "1a")
```

Function types can also mark optional parameters with `= ...` and keyword-only parameters after
`...`, and named arguments are bound statically against the callee's parameter list:

```
def Shape = interface (
    def scale: fn (k: double, ..., around: Point = ...): Shape
)
```

An intersection `A & B` of interface types holds the values that are both, and has the members
of both; `&` binds tighter than `|`, and `is` narrows to an intersection instead of forgetting
what it knew (see [BIP022](docs/design/04-implemented/bip022_intersection-types.md)):

```
def describe = fn (x: Shape & Named): string -> ( x.name() + " " + x.area() )
def s: Shape = pick()
if s is Named then ( describe(s) )      # s: Shape & Named
def maybe: (Shape & Named)? = null
```

A type alias names a type, so that a long one is written once; it is transparent, can take type
parameters, and can be exported (see [BIP023](docs/design/04-implemented/bip023_type-aliases.md)):

```
def ShapeWithText = type Shape & (Named | Label)
def Pair of (A, B) = type entry of (A, B)
def p: Pair of (string, int) = entry("a", 1)
```

Discrete integral scalars (`byte`, `short`, `char`, `int`, `long`) can carry compile-time value
bounds in parentheses — `int(> 0)`, `int(0..<100)`, `int(> 0, != 5)`, `int(!= 0..100)`,
`char('a'..'z')` — backed by the canonical disjoint-interval `IntBounds` domain and erasing to
unboxed primitives at runtime (see [BIP047](docs/design/04-implemented/bip047_scalar-bounds.md)).
Subtyping follows set inclusion (`byte(0..9) <: int(>= 0) <: int`), `if`/`match` comparisons narrow
local variables, discrete range literals derive bounded element types (`0..<100` has type
`range of int(0..99)`), proven non-zero divisors and positive steps certify `nothrow`, `match`
verifies exhaustiveness over bounded domains without `else`, and `is`/`as` check bounds at runtime:

```
def safeRatio = fn nothrow (a: int(>= 0), b: int(> 0)): int -> ( a // b )
def axis = fn (k: int(0..2)): string -> (
    match k
    case 0 then ("x")
    case 1 then ("y")
    case 2 then ("z")
)
for i in 0..<3 do ( assert(safeRatio(12, i + 1) > 0 and axis(i) != "") )
assert((5 as any) is int(> 0) and not ((0 as any) is int(> 0)))
```

### Arrays

`array of T` is Babble's type for plain JVM arrays (`int[]`, `String[]`, `Point[]`, nested arrays — zero wrapper object), created by length (when `T` has a default `0`/`false`/`'\0'`/`null`), from elements with `.of(...)`, or copied from any iterable with `from:` (see [BIP020](docs/design/04-implemented/bip020_array-types.md)):

```
def scores: array of int = (array of int)(3)
scores.set(0, 10); scores.set(1, 20)
assert(scores.size() == 3 and scores.get(1) == 20)

def words = array.of("alpha", "beta")               # array of string
def copied = (array of double)(from: scores)         # array of double: [10.0, 20.0, 0.0]
assert(scores == array.of(10, 20, 0))                # == and printing inspect contents
assert("" + words == "[alpha, beta]")

def parts: array of string = "a,b,c".split(",")      # Java arrays pass directly both ways
java.util.Arrays.sort(parts)
```

### Function effects and contracts

Unannotated functions automatically infer their effects (`pure`, `hermetic`, `deterministic`,
`nothrow`, `borrow`) and algebraic properties (`idempotent`, `commutative`, `associative`,
`monotone`, `injective`), while explicit modifiers turn them into statically verified contracts.
Typed functions that mutate `this` or a parameter declare `mut` explicitly, and call sites check
that a `mut` argument does not alias another argument:

```
axiom java.lang.Math.sqrt: fn nothrow foldable (a: double): double

def hypot = fn nothrow (x: double, y: double): double -> (
    java.lang.Math.sqrt(x * x + y * y)
)

def Counter = class (var value: int = 0) (
    def addFrom = fn mut (other: Counter) -> (
        this.value += other.value
    )
)
def a = Counter(10); def b = Counter(5)
a.addFrom(b)
# a.addFrom(a)   # Error: Exclusivity error: mut target a aliases argument a
```

`axiom Target: fn ...`, `axiom Target: class notnull ( ... )`, and `axiom name: T` declare trusted contracts on Java
classes, methods, constructors, or Babble host bindings (`fn ...: T!` and `fn ... (…): T!` keep
bytecode-inferred effects while stating explicit return/parameter nullability with `!` or `?`);
built-in assumptions about JDK classes, third-party nullability annotations, optimizer folding, and
ordinary built-ins live in `babble-core/src/main/java/org/babblelang/axioms/` while everything else is inferred
from JVM bytecode on the fly (`java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -axioms java.util.ArrayList`
dumps what the compiler assumes or infers, and says which facts it verified from bytecode and which it only
trusts). Inference covers a method that a subclass may override only when the object was built in the same
function; elsewhere, a call to such a method without an axiom is `io`. An axiom that the bytecode disproves is an error. A callback that Java may run on another thread
(`Thread`, an executor, a parallel stream) may not capture mutable data. Java hosts can also annotate APIs with `@Pure`, `@Mut`,
`@Shared`, `@Volatile`, `@Nothrow`, and `@IO` from `org.babblelang.effects` (or configure an engine
with `assumeEffects` / `allowAxioms(false)`, which become axioms of the engine; the embedded
`std/` stays trusted under `allowAxioms(false)` and `allowTopLevelIO(false)`). BIP007's former
`axiom pure on Target` / `io on Target` spelling is gone (`BIP027-D6`). See
[BIP007](docs/design/06-archived/bip007_effects.md), [BIP019](docs/design/04-implemented/bip019_refactoring-axioms.md), and
[BIP030](docs/design/04-implemented/bip030_axiom-nullability-and-inferred-effects.md).

### Interactive mode

`java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar` reads an input, evaluates it, prints its value, and
starts again. An input continues on the next line while it is incomplete: inside
parentheses, inside an unfinished `#( ... #)` comment or `"""..."""` / `r"""..."""` multiline string, or after an
operator, a comma, `=`, `->`, `then`, `do`, or `else` (while unclosed single-line `"..."` and `r"..."`
literals fail immediately on line 1).

```
>> def twice = fn (f: fn (n: int): int, v: int): int -> (
..   f(f(v))
.. )
function twice
>> twice(fn (n) -> ( n + 1 ), 5)
7
>> def name = "world"
"world"
>> println("Hello, ", name)
Hello, world
>> def Point = record (x: int, y: int)
class Point
>> Point(1, 2)
Point(x: 1, y: 2)
>> name + nosuch
Error: No such name: nosuch in <input> at line number 1, column 8
>> :type twice
fn (f: fn (n: int): int, v: int): int
>> :type Point(1, 2)
Point
```

Each input sees what the previous ones defined, classes and interfaces included, and goes
through the same checks as a script. Defining a name again replaces it for what you type
next; functions defined before keep the definition they were written against, so functions
that call each other go in one input. To change a variable they see, assign it: `name = …`.

`:help` lists the few commands: `:type expr` shows the type of an expression without running
it, `:load file.ba` runs a file as if it was typed, `:cancel` (or Ctrl-C) drops an unfinished
input, `:quit` (or Ctrl-D) leaves. On a terminal, lines are edited: Up and Down recall earlier
inputs, multi-line ones whole, kept in `~/.babble_history`; Tab completes names, keywords,
commands, file names after `:load`, and members after a dot (`p.`, `java.lang.Math.`), without
running anything. `-Dbabble.lineEditing=false` reads plain lines instead. The switches below
work here too: `java -Dbabble.mode=interpret -jar …`.
`java -jar … -keep-alive script.ba` runs a script first, and starts with what it defined. The
[design note](docs/design/04-implemented/bip004_repl.md) has the details.

Ray tracing demo
----------------

[examples/raytracer](examples/raytracer/README.md) is a unified ray tracer written maximally in
**pure Babble** — using the standard library (`std/math`, `std/sys.Lcg32` deterministic per-scanline RNG), vectors,
rays, flat AABBs, BVH, six immutable `record` materials (`Lambertian`, `CosineLambertian`, `Metal`, `Dielectric`,
`Emissive`, `Toon`), analytic and implicit 3D geometries (`Sphere`, `Quad` & `Box` with `Translate` /
`RotateY` transforms, oriented `Ellipsoid`, tapered `RoundCone` + Bezier tubes, Fourier-contoured
`SculptedLobe`, and Signed Distance Fields with sphere-tracing `RaymarchedSdf` & 3D cartoon
silhouette outlining following Inigo Quilez's [Raymarching Distance Fields](https://iquilezles.org/articles/raymarchingdf/)),
optional direct area-light sampling (`AreaLight`), and six pure scenes (*Weekend Cover*, *Three Spheres*,
*Baby Triceratops* — a 360°-solid Toon SDF character, *Cornell Box*, *Sculpted SDF Cube*, and *SDF Sculpture*, all shared directly with the [`babblebabble` playground](examples/babblebabble/README.md)) — with only a thin target-specific IO
layer bridging to the JVM (`io/jvm/png.ba`) or WebAssembly (`io/wasm/canvas.ba`).

![The final scene of Ray Tracing in One Weekend, rendered by Babble](examples/raytracer/assets/scene.png)

![Sculpted CSG SDF Cube raymarched in pure Babble](examples/raytracer/assets/sdf_cube.png)

All scenes render **byte-for-byte identically** across `interpret`, compiled JVM (single- or
multi-threaded), ahead-of-time jars, WebAssembly 3.0 on Node.js, WebAssembly 3.0 in the browser,
and native C++17 / Cosmopolitan executables (`-target native`).
To render a multi-threaded PNG on the JVM, build the jar and run `raytracer_jvm.ba`:

```
mvn package
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba cover scene.png 800 20 16
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba sdf-cube sdf_cube.png 800 96 16
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba triceratops triceratops.png
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba cornell-box cornell_box.png 400 256 16
# Adaptive sampling: up to 1024 spp per pixel, stopping once each pixel is known within ±0.01
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba cornell-box cornell_box.png 400 1024 16 0.01
```

For portable PPM output (`raytracer_ppm.ba`), the exact same script runs on the JVM, compiles
ahead of time into a standalone jar (`babblec`), or compiles directly to **WebAssembly 3.0**
(`WasmGC`) for Node.js — producing the exact same `examples/raytracer/assets/scene.ppm` byte for
byte (and [examples/raytracer/wasm_canvas.html](examples/raytracer/wasm_canvas.html) renders any of
the six scenes live to an HTML `<canvas>`):

```
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile examples/raytracer/raytracer_ppm.ba -o raytracer.jar
java -jar raytracer.jar > scene.ppm

java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -target wasm-js examples/raytracer/raytracer_ppm.ba -o raytracer.wasm
node raytracer.mjs > scene.ppm

java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -O2 -target native -arch host examples/raytracer/raytracer_ppm.ba -o raytracer
./raytracer > scene.ppm
```

Pure-Babble Doom (`examples/doom`)
----------------------------------

[examples/doom](examples/doom/README.md) ([BIP080](docs/design/04-implemented/bip080_doom-wasm-and-playground.md)) is a clean-room, Apache-2.0 WITH LLVM-exception pure-Babble Doom Episode 1 engine (`E1M1`–`E1M9`) compiled exclusively to **WebAssembly 3.0** (`WasmGC`, `babblec -O2 -target wasm-js`, no Java backend). It includes a binary WAD loader, front-to-back BSP software renderer (`320x200` and `640x400`), colormap distance lighting, Spectre fuzz, screen melt wipe, Doom physics/collision/combat/AI/specials, DMX 8-bit PCM sound effects over Web Audio API, `localStorage` quicksave/load, and a strict-CSP standalone host ([examples/doom/index.html](examples/doom/index.html)). It defaults to Freedoom Phase 1 (`freedoom1.wad`, BSD-3-Clause, fetched via `examples/doom/fetch_wad.sh` into `target/`) and also accepts any local Doom 1 IWAD (`DOOM1.WAD` / `DOOM.WAD`). Doom is also playable directly inside the [`babblebabble` playground](examples/babblebabble/README.md) through a short editable interpreted Babble launcher (`import("doom.ba")`) linked to compiled `doom.wasm`:

```
mvn -B install -DskipTests
mvn -B -f examples/doom/pom.xml package
node examples/doom/target/doom-selftest.mjs
./examples/doom/fetch_wad.sh
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server -d examples/doom -p 8080
```

Pure-Babble Zstandard (`babble-zstd`)
-------------------------------------

[babble-zstd](babble-zstd/README.md) ([BIP060](docs/design/04-implemented/bip060_babble-zstd.md)) is a standalone Maven module (`org.babblelang:babble-zstd`) implementing full RFC 8878 Zstandard decompression and compression (levels `1..19` across `FAST`..`LAZY2`, raw & formatted `0xEC30A437` dictionaries, concatenated & skippable frames, XXH64 checksums, and zero-allocation `step(...)` streaming) in 100% pure, portable, `wasm-bare`-clean Babble. It ships a `babble-runtime`-only Java API facade (`org.babblelang.zstd.BabbleZstd`), a standalone executable CLI JAR (`babble-zstd-cli.jar`), zero-import WebAssembly 3.0 outputs, and bidirectional differential fuzzing against Meta's reference C `libzstd` (`zstd-jni`, test scope only):

```
mvn -B install -DskipTests
mvn -B -f babble-zstd/pom.xml verify
node babble-zstd/target/zstd-selftest.mjs
```

Building and running
--------------------

Babble needs Java 25 LTS (or later), Maven, and Node.js 24+ (the current LTS baseline, for the WebAssembly 3.0 test suite):

```
mvn package
```

That builds the multi-module Maven reactor (`babble-runtime`, `babble-core`, `babble-backend-jvm`,
`babble-backend-wasm`, `babble-syntax`, `babble-lsp`, `babble-cli`, `babble-crib`,
`babble-maven-plugin`, and `babble-tests`), with
the CLI jar and its dependencies in `babble-cli/target/`, and runs the test suite in all modes:
interpreted, compiled to JVM bytecode (`-O1` and `-O0`), and compiled to WebAssembly 3.0 (Node.js
V8). The CLI jar is Babble's command line:

```
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar                              # the interactive mode
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar script.ba [arguments...]     # runs a script
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -keep-alive script.ba ...    # runs it, then the interactive mode
```

Optional JDK 25+ runtime tuning flags (`BIP074-D5`): pass `-XX:+UseCompactObjectHeaders` (`JEP 519`, default on JDK 27+) to shrink HotSpot object headers on allocation-heavy Babble workloads, or train a Project Leyden AOT cache (`JEP 514`/`515`) with `java -XX:AOTCacheOutput=app.aot -jar app.jar ...` and run with `java -XX:AOTCache=app.aot -jar app.jar ...` for faster startup on `babble-cli` and `babblec` AOT jars.

A script finds its arguments in `args`, a `java.util.List of string`:

```
# hello.ba
var i = 0
while i < args.size() do (
    println("Hello, ", args.get(i))
    i = i + 1
)
```

```
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar hello.ba Ada Grace
Hello, Ada
Hello, Grace
```

Its output goes to the standard output, and its errors and warnings to the error stream. The
exit status is 1 when the script fails, and 2 when it can't be read. With `-keep-alive`, the
interactive mode starts once the script is done, or has failed, with everything it defined:
handy to try out the functions of a file. Options go before the script; what follows it is the
script's.

A program can also be compiled ahead of time, with the modules it imports, into a jar that runs
on a plain JRE, without Babble, or into a WebAssembly 3.0 (`.wasm`) module:

```
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile hello.ba                           # or -o app.jar, -root dir, -dbg
Wrote /home/ada/hello.jar: 1 module
$ java -jar hello.jar Ada
Hello, Ada

$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -target wasm-js hello.ba           # writes hello.wasm + hello.mjs
Wrote /home/ada/hello.wasm: 1 module
$ node hello.mjs Ada
Hello, Ada

$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -target wasm-bare pure.ba          # zero-import standalone .wasm
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -target wasm-js --gpu=auto app.ba  # opt-in WebGPU compute (--gpu=none|auto|webgpu)
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -target wasm-js -wasm-opt hello.ba # optional Binaryen wasm-opt -O3
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -test [--modes=interpret,O1,wasm-O2] [--parity] [dir] # discover & run *_test.ba suites
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -test --watch [--port 7332] [dir]          # live watch runner + JSON API + HTML dashboard
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server -d examples/raytracer -p 8080   # serve browser Wasm demos with proper MIME types
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -lsp                                       # LSP 3.17 server over stdio (or --tcp <port>, --no-oracle)
$ java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -mcp                                       # strictly read-only MCP server over stdio (9 tools)
$ node --experimental-wasm-exnref babble-lsp/wasm/babble-lsp-node.mjs [--mcp]                        # zero-JVM WebAssembly 3.0 (WasmGC) LSP / MCP server
```

The jar holds the program's classes and a tree-shaken copy of Babble's runtime (with runtime
`LocalVariableTable` attributes stripped by default; pass `-dbg` to preserve them, while
`LineNumberTable` and `SourceFile` are always kept), and nothing but `java.base`: no parser, no compiler, no ANTLR or ASM. It starts in about half the
time (a hello world in 100 to 140 ms, against 200 to 270 ms through the engine), compiling the
same program twice gives the same bytes, and errors read as they do through the engine. A
dynamic import only finds the modules the program imports statically. With Babble on the class path,
`java -cp hello.jar:babble-cli/target/babble-cli-1.0-SNAPSHOT.jar:babble-cli/target/lib/* org.babblelang.runtime.jvm.Launcher Ada`, the
others are compiled from their files when they are imported. Imports may not leave the root,
the script's directory by default (`-Dbabble.root=dir` tells a jar moved away from it). See [BIP006](docs/design/04-implemented/bip006_module-sources-and-aot.md) (§5) and [BIP025](docs/design/04-implemented/bip025_compile-to-wasm.md) for WebAssembly 3.0 compilation, `axiom wasm.<mod>.<name>` host imports, and browser/Node.js embedding.

For Maven projects mixing Java and Babble sources (or producing standalone JARs and WebAssembly 3.0
bundles), add `org.babblelang:babble-maven-plugin` (`compile`, `test-compile`, `package-jar`,
`compile-wasm`, `test`, `format`, `format-check`, with incremental per-module recompilation) alongside a
regular `org.babblelang:babble-runtime` dependency (and optionally place standalone `babble-gpu-wgpu/pom.xml` on the runtime classpath to activate native Vulkan/Metal/DX12 compute GPU tensor acceleration via JDK 25 FFM `webgpu.h` bindings, [BIP092](docs/design/04-implemented/bip092_gpu-compute-tensor-backend.md)); see [BIP055](docs/design/04-implemented/bip055_multi-module-maven-and-babble-plugin.md)
and the standalone dogfood builds in [`examples/raytracer/pom.xml`](examples/raytracer/pom.xml),
[`examples/doom/pom.xml`](examples/doom/pom.xml), [`examples/babblebabble/pom.xml`](examples/babblebabble/pom.xml), [`babble-llm/pom.xml`](babble-llm/pom.xml), and [`babble-zstd/pom.xml`](babble-zstd/pom.xml).

### Formatting code

`-format` formats Babble source files:

```
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format < script.ba            # formats the standard input to the standard output
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format script.ba              # prints the file, formatted
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -w script.ba examples  # rewrites the files that change ; a directory stands for its .ba files
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -l examples            # lists the files that would change
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -check examples        # lists them, and exits with status 1 if there are any
```

From Java, it is `org.babblelang.format.Formatter.format(source)` (provided by `babble-syntax`,
which compiles the pure-Babble `WASM_BARE`-clean formatter in `babble/format/` at `-O2` so `-format`,
`babble-maven-plugin`, `-lsp`, `-mcp`, and the WebAssembly 3.0 LSP/playground share one identical
implementation).

It keeps your line breaks, and settles the rest:

```
def fac=fn(n:int):int->(          def fac = fn (n: int): int -> (
  if n<2 then                         if n < 2 then (
  (                                       1  # done
    1 # done                          ) else (
  )                                       n * recurse(n - 1)
  else (                              )
      n*recurse( n-1 );           )
  )

)
```

- four spaces for each level of parentheses, and one more level for a line continuing an
  expression (after an operator, `=`, ...);
- multiline `"""..."""` and `r"""..."""` blocks re-indent uniformly to one indent level past their
  opening line (`(line.indent + 1) * 4` spaces), preserving intentional extra indentation and their
  dedented string value;
- one space around binary operators (`+`, `-`, `*`, `/`, `//`, `%`, ...), `=` (and `+=`, `-=`, `*=`, `/=`, `//=`, `%=`, ...) and `->`, after `,` and `:`, none around `..`/`..<` or inside parentheses
  nor before a call's;
- a block's `(` comes back on the line of its `if`, `while`, function, class..., as do `else` and
  `static`;
- one blank line at most, and none at the start or at the end of a block;
- semicolons only where they separate two expressions of one line;
- no trailing spaces, comments ending consecutive lines aligned, and one newline at the end of
  the file;
- formatter directives (`BIP084`) on standalone `#@` comment lines (strict namespace — unknown,
  misspelled, inline-trailing, redundant, or invalidly placed `#@` directives fail formatting):
  - `#@ keep-sorted:on` / `#@ keep-sorted:off` (default `off`; top-level `on` may run to EOF):
    sorts items in any homogeneous syntactic list (files, blocks, `axiom` members, call/overload/
    parameter/type/pattern/bound lists, `match` `case` arms, `try` `catch` clauses) lexicographically
    by their code token stream while preserving attached leading/trailing comments and blank-line
    cadence; nested regions sort bottom-up;
  - `#@ formatter:off` / `#@ formatter:on` (default `on`; `off` may run to EOF): preserves lines
    strictly verbatim (`\r\n` → `\n` only) while still indenting the marker lines themselves and
    tracking parentheses for subsequent lines. Orthogonal to `#@ keep-sorted:on`, so custom-aligned
    tables wrapped in `#@ formatter:off` can still be kept sorted.

A file with a syntax or directive error is reported and left as it is. The formatter parses its
result, and refuses to produce a text whose parse tree differs from the source's (modulo
permutations inside `#@ keep-sorted:on` regions).

From Java, Babble is used through the standard
[JSR 223](http://www.jcp.org/en/jsr/detail?id=223) `javax.script` API:

```java
ScriptEngine engine = BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
engine.put("name", "world");
engine.eval("println(\"Hello, \", name)");
```

Undeclared bare names are rejected at compile time (`No such name: …`) across scripts, modules,
the interactive mode, `babblec` jars, and WebAssembly. `eval` (and `BabbleSession`) seed the keys
currently present in the `ScriptContext`'s `ENGINE_SCOPE` as read-only `any` bindings so one-line
JSR 223 scripts work directly; pre-compiled `CompiledScript`s (`engine.compile(...)`) and modules
declare any external host binding statically with `axiom name: T` (e.g. `axiom name: string`),
which gives it a real static type and enforces it at the runtime boundary.

A script that imports modules by relative paths needs its own file name, which the host gives
with `engine.put(ScriptEngine.FILENAME, path)`; without it, paths are relative to the working
directory.

Output goes to the `ScriptContext`'s writer, so a host can capture it with
`context.setWriter(...)`. Scripts are compiled to bytecode by default; `-Dbabble.mode=interpret`,
or `engine.put("babble.mode", "interpret")`, runs them in the interpreter instead, which is much
slower but kept as the reference the compiler is tested against. For a look at what
the compiler generates, `-Dbabble.dumpClasses=<dir>` writes the class files for `javap -c -p`.
Type checking is always on, and declared types are enforced at runtime. Imported modules are files by default; a host can serve them from
elsewhere, memory or a database, with `engine.put("babble.moduleSource", source)` and its own
`org.babblelang.engine.ModuleSource`.

A host can also keep a session, whose inputs see each other's definitions, as the
interactive mode does:

```java
BabbleSession session = ((BabbleScriptEngine) engine).newSession();
session.eval("def double = fn (n: int): int -> ( n * 2 )");
session.eval("double(21)");    // 42
```

### System properties

Babble reads these system properties, given to the JVM as `-Dname=value` (`java -Dbabble.mode=interpret -jar
babble-cli/target/babble-cli-1.0-SNAPSHOT.jar script.ba`). Those marked *engine* can also be set on a script engine,
`engine.put(name, value)`, which wins over the property.

|             Property             |                                                             Values                                                             |                                                                                                                                                                                                                                                                                                                                                                                                                                                   What it does                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|----------------------------------|--------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `babble.mode` (*engine*)         | `compile` (default), `interpret`, `babblebabble`                                                                               | Compiles scripts to JVM bytecode, runs them in the Java parse-tree interpreter, or runs them in `babblebabble`, the portable pure-Babble interpreter ([BIP035](docs/design/04-implemented/bip035_babblebabble.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `babble.babblebabble.hostOpt`    | `0`, `1`, `2` (default `2`)                                                                                                    | Host compiler optimization level used when compiling `babblebabble` itself in `babble.mode=babblebabble`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| `babble.babblebabble.hostCheck`  | `true`                                                                                                                         | Runs the Java front-end type/effect checker ahead of `babblebabble` execution (optional before `BIP035-I6`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| `babble.opt` (*engine*)          | `0`, `1` (default), `2`                                                                                                        | The optimization level in compiled mode, as `-O0`/`-O1`/`-O2` on the command line ([BIP014](docs/design/06-archived/bip014_optimization-passes.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| `babble.inlineNodes`             | a size in HIR nodes, `35` by default                                                                                           | The largest function `-O1` and `-O2` inline, `0` to inline nothing; cross-module inlining in `babblec` gets the same limit (`35` by default). An `-O2` CSE temporary counts as the expression it replaced. Read once per JVM.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| `babble.jvmInlineBytes`          | a caller bytecode budget in bytes, `300` by default (`< 0` = unlimited)                                                        | Target JVM caller bytecode cliff (`BIP063`, [bip063_jvm-c2-aware-hir-inlining.md](docs/design/04-implemented/bip063_jvm-c2-aware-hir-inlining.md)) protecting HotSpot C2's `325 B` `FreqInlineSize` budget on callable owners (`4,000 B` OSR-safe ceiling on one-shot initializers; WebAssembly targets unaffected).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| `babble.aegraph.maxNodes`        | an e-class count, `1024` by default                                                                                            | Maximum per-function e-class budget for `-O2` `HirAeGraphPass` ([BIP057](docs/design/04-implemented/bip057_cranelift-style-acyclic-egraph.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `babble.verify` (*engine*)       | `true`                                                                                                                         | Checks what the compiler builds: `HirVerifier`, `java.lang.classfile`'s `ClassFile.verify` (plus LVT bounds validation) on every generated class, and the WebAssembly validator. The test suite runs with it.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| `babble.dumpIr` (*engine*)       | `true` (or `all`, `stderr`), `hir`, then optionally `:before` or `:after:<Pass>`, then optionally `:canonical`; or a directory | Prints the IR before and after optimization to the error stream, or of one stage, in the canonical form of the IR goldens with `:canonical` ([BIP029](docs/design/04-implemented/bip029_batest-v2-and-ir-goldens.md)); a directory gets one file per module and stage instead. The passes are `HirEGraphSimplify`, `TensorOpt`, `Inline`, `ScalarReplace`, `FbipReuse`, `HirDce`, `HirLicm`, `HirPredicateReorder` at `-O1`, and `HirSccp`, `HirAeGraph`, `TensorOpt`, `PipelineRewrite`, `HirConstClone`, `Inline`, `ScalarReplace`, `FbipReuse`, `HirDce`, `HirLicm`, `HirPredicateReorder`, `HirArrayIdiom` at `-O2` ([BIP033](docs/design/04-implemented/bip033_tensors.md), [BIP039](docs/design/06-archived/bip039_mir-deorbitation.md), [BIP042](docs/design/04-implemented/bip042_egraph-pipeline-rewrites.md), [BIP078](docs/design/04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md)). |
| `babble.dumpClasses`             | a directory                                                                                                                    | Writes the generated `.class` files there, for `javap -c -p`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| `babble.trace`                   | `true`                                                                                                                         | Prints a bytecode listing of every generated class to the error stream.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| `babble.dumpWasm`                | `wat` or `true`                                                                                                                | Prints the WebAssembly text of a `-target wasm-js` / `wasm-bare` compilation to the error stream.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| `babble.wasmDebugNames`          | `true`                                                                                                                         | Writes the full debug name section into `.wasm` modules.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| `babble.diagnostics` (*engine*)  | `rich` (CLI/REPL default), `plain` (JSR-223 default), `json`                                                                   | Diagnostic rendering format (`--error-format=rich\|plain\|json`, [BIP062](docs/design/04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| `babble.color` (*engine*)        | `auto` (default), `always`, `never`                                                                                            | ANSI color policy for rich diagnostics (`--color=auto\|always\|never`, honoring `NO_COLOR`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| `babble.maxErrors` (*engine*)    | non-negative integer, `20` by default (`0` = unlimited)                                                                        | Maximum accumulated compile errors reported per compilation (`--max-errors=N`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `babble.denyWarnings` (*engine*) | `true`, `false` (default)                                                                                                      | Promotes compile-time `W00xx` warnings to compile errors (`--deny-warnings` / `-Werror`, [BIP066](docs/design/04-implemented/bip066_static-bug-and-hygiene-checks.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| `babble.stackTrace`              | `babble` (default), `none`, `full`                                                                                             | Stack-trace formatting mode for uncaught runtime errors (`babble` = demangled Babble + Java interop frames, `none` = omit stack trace, `full` = Babble trace followed by raw JVM trace; [BIP062](docs/design/04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| `babble.dumpAxioms`              | Java classes or packages, comma-separated                                                                                      | Prints what the compiler assumes about them (curated or inferred from bytecode, verified or trusted) to the error stream, like `-axioms`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| `babble.axioms.report`           | `true`                                                                                                                         | Reports curated axioms that bytecode analysis already infers as strong or stronger.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `babble.checkAxioms` (*engine*)  | `true`                                                                                                                         | Fuzzes the script's `axiom`-declared functions against their declared properties when it runs ([BIP007](docs/design/06-archived/bip007_effects.md)).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| `babble.root`                    | a directory                                                                                                                    | The root a `babblec` jar compiles the modules it lacks from, when Babble is on its class path (default: the one its index gives, relative to the jar).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| `babble.history`                 | a file                                                                                                                         | Where the interactive mode keeps its inputs (default: `~/.babble_history`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| `babble.lineEditing`             | `false`                                                                                                                        | Reads plain lines in the interactive mode instead of editing them with JLine.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |

Hosts embedding the engine also have attributes that are not system properties:
`babble.moduleSource` (where imports come from, a `ModuleSource`), `babble.irObserver` (an
`IrObserver` receiving IR snapshots), and `babble.aotCrossModule` / `babble.aotInlineCache`, which
`babblec` sets for cross-module inlining.

Implemented Features
--------------------

Language features:

- [x] no C-style brackets ! Those are nasty to type on most keyboards, especially on Apple keyboards.
- [x] in fact, there is only one type of brackets in Babble: parentheses `( )`. The grammar is predicate-free LL(1)/LL(2) (`BIP012`, `RM006`) and is parsed by a zero-dependency pure-Java 25 recursive-descent and 18-level Pratt parser ([docs/GRAMMAR.md](docs/GRAMMAR.md), [BIP015](docs/design/04-implemented/bip015_ast-in-the-front-end.md)).
- [x] no semicolons at end of line: newlines are significant and end the current statement, except after tokens that call for a continuation (operators, `,`, `=`, `->`, `then`, `do`, `or`, ...). Semicolons are only needed to separate multiple statements on the same line, and optional trailing commas are accepted across all parenthesized comma-separated lists ([BIP069](docs/design/04-implemented/bip069_grammar-consistency-and-readability.md)).
- [x] everything is an expression, including blocks, `if`, `match`, `while`, `for`, `try`/`catch`/`finally`, and `throw`.
- [x] block scope: blocks, `if` branches, `match` `case`/`else` arms, `while` bodies, `for` bodies, and `try`/`catch`/`finally` blocks are scopes, and names are hoisted to the start of their scope.
- [x] pattern matching (`RM024`, see [BIP038](docs/design/04-implemented/bip038_pattern-matching.md)): expression-oriented `match x case <pattern> [if <guard>] then (...) else [def rest] (...)` with explicit `def` bindings (`def x`, `def x: T`), value/constant, binding-free OR (`p1 or p2`), union type (`is A | B`), relational (`<`/`<=`/`>`/`>=`/`==`/`!=`), `BIP031` range (`lo..hi`/`lo..<hi`), and `in container` membership patterns (also the `x in c` / `x not in c` operators, `BIP038-I6`), positional/named/partial Babble & Java `record` destructuring, `is list(...)` / `is array(...)` sequence destructuring with fresh `...def tail` slices, mandatory compile-time Maranget exhaustiveness & reachability (`bool`, `T?`, unions, Java `enum`/`sealed`, nested records, sequence lengths) with counterexample witnesses & redundant-`else` warnings, pure (side-effect-free) `case` pattern expressions and `if` guards, `borrowed`/`@UNIQUE` ownership & `SizeChangeTermination` structural descent, JVM `TABLESWITCH`/`LOOKUPSWITCH`/string hash-switch/AOT enum switch-map lowering, `-O1` constant folding & `ScalarReplacePass` SROA on `match RecordNew(...)`, `-O2` `HirSccpPass` constant-branch folding, and WebAssembly 3.0 `br_table`/`ref.test`/`struct.get` lowering.
- [x] immutable `def` and mutable `var` bindings ([BIP034](docs/design/04-implemented/bip034_immutable-def-and-mutable-var.md)), plus generalized unnamed `_` discard bindings (`def _ = expr`, `for _ in xs`, `fn (_, x)`, `init (_, x)`, `catch _: Ex`, `else def _`, [BIP066](docs/design/04-implemented/bip066_static-bug-and-hygiene-checks.md)): `def` bindings (including `export`s, `interface` members, public `static` members, `record` fields, and function parameters by default) cannot be reassigned, while `var` explicitly opts into reassignment on locals, module-private top-level bindings, `class` fields, `private var` static fields, and optional `fn (var ...)` parameters; enables pure function/class `NameRead`s (`name_read Pair {pure}`), per-field `def` immutability (`READ_FROZEN` and `ACC_FINAL` typed `<init>` constructors), value-capture without `Cell` allocation, and constant-folding inline caches in `Bootstrap.NameCache`/`SelectCache`.
- [x] exception handling: expression-oriented `try (...) catch [e] [: A | B] (...) finally (...)`, `throw` (`Type.NOTHING`), lowercase core `exception` type (`BabbleException`), direct JVM `Throwable` propagation, open nominal Babble exceptions via `ThrownException` isolated from Java `Exception`/`RuntimeException` catches, untyped non-`Error` catch-all, forbidden escaping `return`/`break`/`continue` in `finally` with automatic `addSuppressed`, `nothrow` restoration & dead-catch warnings, intra-procedural local-catch `borrowed` provenance, JVM `exception_table` + inline `finally` duplication with `try`-range splitting, and `-O1` dead-catch elimination (see [BIP028](docs/design/04-implemented/bip028_exception-handling.md)).
- [x] first-class iterators, `for ... in ... do (...)` loops, and uniform `break [expr]` / `continue` across `while` and `for` loops, plus parameterized static factories `(list of int).of(...)` / `list.of(...)` (`RM009`, see [BIP013](docs/design/04-implemented/bip013_iterators.md)).
- [x] first-class ranges, modulo and integer division (`RM019`, see [BIP031](docs/design/04-implemented/bip031_ranges.md)): immutable covariant `range of T` (`lo..hi`, `lo..<hi`), discrete progressions with `(lo..hi).step(k)` and `.reversed()`, floored `%`, `%=`, `//`, and `//=` (`-1 % 5 == 4`, `-7 // 2 == -4`, `def mod`/`def floorDiv` operator methods), `@TERMINATING` certification, allocation-free counted `for` loops and `.contains()` deforestation across JVM (`-O0`/`-O1`/`-O2`) and WebAssembly 3.0, power-of-two bitmask/shift and non-negative-dividend `IREM`/`IDIV` lowering, and E-graph algebraic laws.
- [x] functions (`fn (...) -> (...)`), supporting `: void` unit returns (with implicit trailing-expression discard, [BIP077](docs/design/04-implemented/bip077_numerical-ergonomics-codegen-and-stdlib.md)), bare `return`, recursion (`recurse`), and closures.
- [x] self tail calls (`recurse(...)`, a function's own `def`, `this.m(...)`) run in constant stack space in every mode, and code that never ends must say so with `forever (...)` (`docs/design/04-implemented/bip024_tail-calls.md`).
- [x] the `literally (...)` optimization barrier (`RM026`, see [BIP048](docs/design/04-implemented/bip048_literally-optimization-guard.md)): its block keeps its `-O0` HIR under `-O1`/`-O2` and is an opaque value to the code around it, transparent to types and effects, printed as `(literally ...)` in `hir` goldens, with no run-time cost in any backend.
- [x] first-class function objects, functions are stored in variables and can be passed around as parameters.
- [x] positional, statically bound named, optional (`= ...` in function types & interfaces, with `$spec` missing-argument masks), keyword-only (`...`), and variadic rest (`xs: T...`, a generic `Iterable of T` backed by `ArgumentsView` and primitive variants) parameters, plus `...e` spread arguments into any sequence parameter (`BIP021-I1`, `BIP021-I4`, see [BIP021](docs/design/04-implemented/bip021_optional-variadic-overloaded-arguments.md)).
- [x] closed overload sets (`overload (f, g, ...)`) and set types (`overload (fn ..., fn ...)`): static ambiguity checking with witnesses where sets are built, most-specific resolution with numeric widening ranks, union/nullable runtime splits, overloaded class/record/static/interface methods, Java interface overload bridges, and overloaded operator methods (`BIP021-I5`–`I6`, see [BIP021](docs/design/04-implemented/bip021_optional-variadic-overloaded-arguments.md)).
- [x] basic types: `byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, `bool`, `char`, `string`, `null` (with `0x`/`0b`/`0o`/hex-float/`F16`/`BF16`/`_` numeric literals and `\xHH`/`\u{...}` escapes, [BIP033](docs/design/04-implemented/bip033_tensors.md), [BIP069](docs/design/04-implemented/bip069_grammar-consistency-and-readability.md)), immutable dimensionally-safe `tensor of (DType, ...)` core types (static/symbolic/path-dependent/dynamic/labeled shapes, postfix `Batch...` spreads, E-graph algebraic `dim` constraints `D == H * K`, unified `dim` (`int(>= 0)`) path-dependent dimensions across records/classes/interfaces/functions, post-header `where` dimension constraints with hybrid `if`-narrowing + runtime checks, named `of (D = ...)` refinements with automatic constructor synthesis and runtime `is`/`as` narrowing, variance-aware widening, `matmul`/`matmulIndexed`/`einsum`/`topk`/`repeatInterleave`/`sliceUpdate`, quantized `fromMmap` over cross-target 64-bit `std/io` `MappedRegion`/`MappedFile`, `TensorOptPass` fusion/view algebra (including symbolic & path-dependent shapes, `OP_CLAMP`, multi-use `def` DAG fusion, `-O2` `OP_FLASH_ATTENTION` Scaled Dot-Product / Grouped-Query Attention fusion, compile-time `$fused$N` unboxed `float[]` JVM specialization, and AOT `WgslFusedKernelGen` + 47 built-in WGSL compute shaders across WebAssembly WebGPU `--gpu=auto|webgpu` and optional JVM `babble-gpu-wgpu` Vulkan/Metal/DX12), and `const unique` `FbipReusePass` Pattern C in-place reuse, [BIP033](docs/design/04-implemented/bip033_tensors.md), [BIP079](docs/design/04-implemented/bip079_existential-dim-packing-for-records.md), [BIP087](docs/design/04-implemented/bip087_symbolic-shape-tensor-egraph-rules.md), [BIP090](docs/design/04-implemented/bip090_generic-tensor-kernels-fused-codegen-and-matmul-indexed.md), [BIP092](docs/design/04-implemented/bip092_gpu-compute-tensor-backend.md)), bounded discrete scalars (`int(> 0, != 5)`, `int(0..<100)`, `char('a'..'z')` over canonical disjoint closed intervals, erasing to unboxed primitives with `is`/`as` runtime checks, derived `range of int(lo..hi)` literals, `nothrow` `//`/`%`/`.step(k)`/`array(n)` proofs, exhaustive `match`, and `-O2` CVRP seeding, [BIP047](docs/design/04-implemented/bip047_scalar-bounds.md)), `array of T` over plain JVM arrays (`(array of int)(100)`, `.of(...)`, `from:`, `size()`/`get`/`set`, content equality and printing, [BIP020](docs/design/04-implemented/bip020_array-types.md)), fixed-arity immutable structural `tuple of (T0, ..., Tn-1)` (`tuple(...)` with `...t` spread splicing, literal-index narrowed `t.get(k)`, `t.size()`, `Iterable`/`Comparable`, `is`/`as`, and `match` destructuring with `...def tail`) and variadic type parameter packs (`fn of (Args..., R)`, `tuple of (Args...)`, `args: Args...`, `f(...args)`, [BIP059](docs/design/04-implemented/bip059_tuples-and-variadic-type-packs.md)), covariant `range of T` ([BIP031](docs/design/04-implemented/bip031_ranges.md)), open core collection interfaces (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, mapped to `java.util` on JVM and backed by pure-Babble `Open*` interfaces across all targets, with read-only vs. mutable `E0312` checking, symmetric content-based `==`/`hashCode`/`toString`, `std/collections` portable subtyping, and `getOrDefault`/`getOrBuild`/`getOrFill` map lookup helpers, [BIP106](docs/design/04-implemented/bip106_open-collection-interfaces.md)), functions (`fn (...): R`) and polymorphic function types (`fn of T (...): R`), overload set types (`overload (fn ..., fn ...)`), union types (`A | B`), intersection types of interfaces (`A & B`), type aliases (`def T = type A | B`), nullable types (`T?`, `list? of T`, postfix `e!`), `any` / `any?`, and generic/parameterized types with upper bounds (`Box of (T: B)`, `list of int`, `java.util.List of string`).
- [x] multiline & raw string literals: strictly single-line `"..."`, strict JEP 378 `"""..."""` with compile-time closing-delimiter dedenting (`\s`, `\<newline>`, no mixed tabs/spaces, uniform trailing-space stripping), and minimal raw `r"..."` / `r"""..."""` (`BIP026-I1`, see [BIP026](docs/design/03-in-progress/bip026_multiline-strings-and-string-templates.md)).
- [x] modules: a file exports some of its definitions with `export`, and another gets them with `import("file.ba")`.
- [x] object model: classes, anonymous class/record instantiation, interfaces with default methods, overloaded members, and generic interface methods, records (`record`), private and static members, dedicated `init` constructors (`[private] init [effects] [(params) ->] (...)`, declarative bodies, uninitialized `def`/`var` fields with static definite/single-assignment `FieldInitAnalysis`, closed `BIP021` constructor overloading, `this(...)` delegation with pre-delegation locals, pure-by-default constructor effects, direct JVM `<init>` with `ACC_FINAL` on all `def` fields, and WasmGC local-staged immutable `struct.new`), `is`, `same` and `classof` (see [BIP002](docs/design/04-implemented/bip002_object-model.md), [BIP012](docs/design/06-archived/bip012_grammar-improvements.md), [BIP021](docs/design/04-implemented/bip021_optional-variadic-overloaded-arguments.md), and [BIP040](docs/design/04-implemented/bip040_constructors.md)).
- [x] enumerations (`enum`, [BIP056](docs/design/04-implemented/bip056_enums.md)): closed nominal symbolic (`enum (...)`) and value-backed (`enum of T (...)` for exact-equality `const shared` types including unions like `int | string` and immutable `record`s, disallowing `float`/`double`) declarations with explicit constant aliases (`def ALIAS = CANONICAL`), methods, `implements` (including interface field satisfaction), `static (...)`, declaration-order total ordering and discrete `EnumRange` progressions (`E.A..E.B`, `.step(k)`, `.reversed()`, `for`, `match` range arms), exhaustive `match` checking, real JVM `java.lang.Enum` + `TABLESWITCH`, WasmGC immutable struct singletons + `br_table`, `-O1`/`-O2` constant/bounds/E-graph optimizations, and full dogfooding across `std/` (`IoErrorKind`, `NetErrorKind`, `SysErrorKind`, `FfiErrorKind`), `examples/babblebabble/`, and `examples/raytracer/` (`Axis`, `SceneId`).
- [x] type-safe unboxed flagsets (`flagset of E`, [BIP082](docs/design/04-implemented/bip082_type-safe-unboxed-flagsets.md)): strictly immutable (`const shared`, `Send & Sync`), zero-allocation bitmask value type over any Babble `enum` `E` with `<= 64` canonical constants (`1 << e.ordinal` for symbolic enums; exact `e.value` for single-bit power-of-two `enum of int`/`long`), lowering to a single unboxed `int`/`long` (`i32`/`i64`) on JVM and WebAssembly 3.0 with type-inferred `flagset(...)`, bitwise/set operators (`|`, `&`, `^`, `~`, `|=`, `&=`, `^=`), `e in fs` / `e not in fs` membership, zero-allocation `for e in fs` bit-scan loops (`ctz` + `m &= m - 1`), `size()` (`popcnt` with static `0..N` bounds), `nothrow` `fromBits` (`(flagset of E)?`) and `fromBitsTruncating` wire bridging, `-O1`/`-O2` constant folding, and full dogfooding across `examples/doom`, `babble-zstd`, and `std/io` (`OpenFlag`, `openWriteWithFlags`).
- [x] Java interop both ways: Java classes, generic types, multi-bound Java `TypeVariable`s (`BIP022-I2`), and Java varargs calls (`BIP021-I2`, Phase 3 resolution and direct `NEWARRAY`/`ANEWARRAY` lowering) used directly from Babble, Babble functions eagerly converted to Java functional interfaces and SAM+marker intersections (`Runnable & Serializable`) via `LambdaMetafactory.altMetafactory` (`FLAG_MARKERS`), Babble classes implementing Java (including generic and overloaded) interfaces, and Java nullability alignment (`@NotNull`/`@Nullable`/JSpecify, mapped `java.base` parametric nullness, and defensive boundary checks, see [BIP011](docs/design/04-implemented/bip011_core-types.md), [BIP021](docs/design/04-implemented/bip021_optional-variadic-overloaded-arguments.md), and [BIP022](docs/design/04-implemented/bip022_intersection-types.md)).
- [x] static type checking: call-site parameter inference for non-exported/non-escaping callables, required annotations on exports, escapes, interfaces and uncalled functions, bidirectional local inference, generic function literals (`fn of T`), bounded type parameters (`of (T: B)` including F-bounds and `A & B` intersection bounds), polymorphic function types (`BIP021-I3`), generic call/constructor inference (`C of T (...)` and inferred `C(...)`), strict non-nullability with `T?`, `T!` (`T! == T` everywhere, projecting `null` off nullable types/aliases, enforced on concrete reference types in Java axioms per [BIP030](docs/design/04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), and `e!`, union types (`A | B`), safe navigation (`?.`), null-coalescing (`otherwise`, [BIP081](docs/design/04-implemented/bip081_null-coalescing-otherwise-operator.md)), invariant mutable generics with covariant `record`/`entry`/`borrow` parameters, flow-sensitive narrowing (`is`, intersecting interfaces, `else` subtraction, `== null`/`!= null`/truthiness), checked `as` casts and sound top type `any` / `any?`, and runtime checks at casts and Java boundaries (see [BIP003](docs/design/06-archived/bip003_type-system.md), [BIP008](docs/design/04-implemented/bip008_static-typing.md), [BIP011](docs/design/04-implemented/bip011_core-types.md), [BIP021](docs/design/04-implemented/bip021_optional-variadic-overloaded-arguments.md), and [BIP030](docs/design/04-implemented/bip030_axiom-nullability-and-inferred-effects.md)).
- [x] static function effects, 2×3 reference capabilities, algebraic contracts, termination, and HOF forwarding (`RM002`, `RM007`, `RM008`, `RM009`, `RM012`, `RM036`): pure-by-default opt-out surface syntax (`io`, `volatile`, `mut`, `shared`, `unique`, optional `borrowed` and `const`, opt-in `nothrow`, `axiom pure`, `fn calling f`), unified 2×3 `{const, mut} × {unique, borrowed, shared}` reference capability grid (`BIP053-I3`) with type-side capability words (`x: mut T`, `x: shared T`, `x: unique T`, `x: borrowed K`), viewpoint adaptation, intra-procedural `BorrowLiveness`, `AliasHeap`-gated `freeze`/`move`/`discard`, `ModalKindTable` deep immutability, Bourdoncle WTO fixed-point inference and verification of internal orthogonal traits, E-graph & partial-derivative sign-domain algebraic property verification (`idempotent`, `commutative`, `associative`, `monotone`, `injective`, formally verified in Lean 4 + Z3 per `BIP046-I2` with `babble-core` property-bridge tests), prefix-overlap static `mut` exclusivity, polynomial Size-Change Termination (`SCP`) + curated finite-collection `for`-loop `@TERMINATING` certification, unused pure expression checks (`BIP007-D8`, `BIP027-D8`), single-pass cross-module/interface/first-class callback-effect forwarding (`fn calling f`), `axiom` Java contracts (`axiom Target: fn pure`, `class notnull`, `fn ...: T!` / `fn ... (…): T!` keeping bytecode-inferred effects while stating nullability per [BIP030](docs/design/04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), `org.babblelang.effects` host annotations (`@Pure`, `@Volatile`, `@Shared`, `@IO`, `@Mut`, `@Unique`, `@Nothrow`), default-on `java.lang.classfile` bytecode effect analysis, property-based `babble.checkAxioms` fuzzing, and built-in core type effect profiles (see [BIP007](docs/design/06-archived/bip007_effects.md), [BIP011](docs/design/04-implemented/bip011_core-types.md), [BIP016](docs/design/06-archived/bip016_consolidating-effect-annotations.md), [BIP017](docs/design/04-implemented/bip017_higher-order-function-effects.md), [BIP019](docs/design/04-implemented/bip019_refactoring-axioms.md), [BIP027](docs/design/06-archived/bip027_tackling-complexity-in-the-compiler.md), [BIP030](docs/design/04-implemented/bip030_axiom-nullability-and-inferred-effects.md), [BIP046](docs/design/04-implemented/bip046_formal-verification-strategies.md), and [BIP053](docs/design/04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)).
- [x] native C/Java bitwise operators (`~`, `<<`, `>>`, `>>>`, `&`, `^`, `|`, plus compound `&=`, `|=`, `^=`, `<<=`, `>>=`, `>>>=`): modern bitwise-above-comparison precedence (`<<`/`>>`/`>>>` > `&` > `^` > `|` > non-associative `..`/`..<` > non-associative predicates, [BIP069](docs/design/04-implemented/bip069_grammar-consistency-and-readability.md)) preserving pure-`SLL` `match` `or`-patterns, integral (`int`/`long`, masked shifts) and non-short-circuiting `bool` semantics, overloadable class operator methods (`bitNot`, `bitAnd`, `bitOr`, `bitXor`, `shl`, `shr`, `ushr`), `-O2` `HirSccpBounds` range tightening, and direct JVM/Wasm lowering (`RM031`, [BIP051](docs/design/04-implemented/bip051_standard-library.md)).
- [x] portable standard library (`import("std/...")`) and module search path (`-I` / `-path` / `babble.path` / `--no-std-override`, `RM031`, [BIP051](docs/design/04-implemented/bip051_standard-library.md), [BIP083](docs/design/04-implemented/bip083_stdlib-ergonomics-and-dogfood-lifting.md), [BIP104](docs/design/04-implemented/bip104_wasm-js-exports-stdlib-codecs-and-babble-playground-core.md), [BIP107](docs/design/04-implemented/bip107_functional-autograd-and-neural-optimizers.md)): strictly acyclic 4-layer DAG across 20 modules (incl. `std/autograd`, `std/nn`, `std/test` & `std/test/host`): `std/atoms` (auto-imported prelude with `Iterable`/`Iterator`/`Comparable`/`Comparator`/`Appendable`/`Closer`/`MemoryBuffer`/`Allocator` plus `STDERR`), `std/math` (bit-exact `fdlibm`/`StrictMath`, scalar limits, floor/ceil/unsigned/bit/angle/interpolation helpers, used by `examples/raytracer` and `examples/doom`), `std/text` (`StringBuilder`, streaming `Utf8Decoder`, `StringScanner`, `nothrow` `parse*`/`parseUnsigned*`/`parseHexDouble`, `split`/`splitLines`/`normalizeNewlines`/`trim*`/`strip*`/`expandTabs`, `formatInt`/`formatHex`/`formatFixed`/`formatBytes`, `joinToString`, hex/base64/RFC 4648 §5 `encodeBase64Url`/`decodeBase64Url`), `std/binary` (`ByteBuf`, checked sticky-error `BinaryReader`, `ForwardBitReader`/`ForwardBitWriter`, `ByteRingBuffer`, `packFourCC`/`unpackFourCC`), `std/hash` (streaming & one-shot `Xxh64` plus IEEE 802.3 `Crc32`/`crc32`/`crc32Utf8`), `std/json` (pure RFC 8259 `sealed interface JsonVal` parser, serializer, and typed accessors), `std/cli` (`ArgParser`/`ParsedArgs`/`CliError`), `std/func` (lazy `Seq` + top-level helpers including `find`/`findIndex`/`chunked`/`reduceNonEmpty`/`reduceBalanced` lifted to `-O2` `BIP042` zero-allocation loops, plus variadic-pack `compose`, `partial`, `memo`, `memoFix`, `Memo`, and `MemoFix` per [BIP059](docs/design/04-implemented/bip059_tuples-and-variadic-type-packs.md)), `std/collections` (statically acyclic `ArrayList`/`LinkedHashSet`/`LinkedHashMap`/`TreeSet`/`TreeMap`, zero-wrapper `java.util.*` JVM overlay, `Deque`/`PriorityQueue`/`BitSet`/`LruCache`/`IntBuf`/`ShortBuf`/`HandleTable`/`Trie`/`MutableTrie`/`DaTrie` with offset-aware prefix matching and `getOrDefault`/`getOrBuild`/`getOrFill` helpers, `sortArray*`/`getOrPut`/`retainIf`/algorithms), `std/autograd` (zero-baggage functional automatic differentiation `grad`, `valueAndGrad`, `vjp`, `jvp`, `checkpoint`, `stopGradient`, `customVjp`, `checkGrad`, and static parameter-tree combinators `zerosLike`..`zipLeaves4`), `std/nn` (pure `wasm-bare`-clean functional optimizers `sgd`/`adam`/`adamW`/`rmsprop`, 7 LR schedules, `globalNorm`/`clipByGlobalNorm`/`clipByValue`, layers `relu`..`embedding`, and analytical `customVjp` `crossEntropyLoss` + `mseLoss`/`l1Loss`/`huberLoss`/`binaryCrossEntropyWithLogits`), `std/sys` (`Random`/`Rng`/`Lcg32`/`Env`/`Process`/`homeDir`/`cacheDir`/`SystemAllocator`/`BumpArena`), `std/time` (`Duration`/`Instant`/`Clock`/`FakeClock`/`Stopwatch`/`measure`), `std/io` (contextual `io` keyword, `Reader`/`Writer`/`Seeker`/`Buffered*`/`Bytes*`/`DiscardWriter`/`MappedCursor`/`Path`/`Fs`/`using`, `copyWithProgress`, binary-safe `rawStdout`/`rawStderr`, `print`/`eprint`/`eprintln`/`readLine`), `std/net` (`IpAddr`/`SocketAddr`/`Url` with RFC 3986 `resolve`/`resolveUrl`, `HttpClient` with cross-origin auth-safe redirects across JVM & Node `wasm-js`, JVM TCP/UDP sockets), `std/parallel`, `std/gpu` (portable opt-in compute GPU availability, device/buffer limits, VRAM usage/budget controls, and synchronization across JVM, `wasm-js`, and `wasm-bare`, [BIP092](docs/design/04-implemented/bip092_gpu-compute-tensor-backend.md)), and `std/ffi` (`ByteSlice` LE/BE codecs, `borrowed` `withArena`, plus target-gated `std/ffi/jvm`, `std/ffi/js`, `std/ffi/c`).
- [x] functional ahead-of-time automatic differentiation, neural optimizers, and quantized LLM fine-tuning ([BIP107](docs/design/04-implemented/bip107_functional-autograd-and-neural-optimizers.md)): zero-baggage immutable `Tensor`s (`scatterAdd`, `sign`, `sliceScatterAdd`, `unfoldBackward`, plus parallel streaming quantized backward `W_quant^T @ dY` over `Q4_0`/`Q8_0`/`Q2_K`/`Q4_K`/`Q5_K`/`Q6_K`/`MXFP4`), static `DifferentiableTree` typing (`E0246`–`E0247`) over scalars, tensors, tuples, `dim`-carrying records, `T?` optionals, lists, and arrays, dual-engine execution via ahead-of-time HIR source-to-source `HirAdPass` (`org.babblelang.opt.hir.ad`: forward-mode `jvp`, reverse-mode `vjp`/`grad`/`valueAndGrad`, `$loopTape` structured `if`/`match`/`for`/`while` reversal, `checkpoint` activation rematerialization, `customVjp`, higher-order `grad(grad(f))` / `jvp(grad(f))`, and specialized zero-reflection tree combinators feeding `-O1`/`-O2` `TensorOptPass`, `ScalarReplacePass`, and `FbipReusePass` across JVM and WebAssembly 3.0) paired with an independent `ScopedValue`-based `InterpreterAutogradOps` parity oracle, and end-to-end QLoRA supervised fine-tuning (`--finetune`, `--save-lora`, `--lora`, `.balora` persistence) of `DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M` inside `-Xmx4g` in `babble-llm/`.
- [x] numerical ergonomics, core `slice of T`, and stdlib completeness ([BIP077](docs/design/04-implemented/bip077_numerical-ergonomics-codegen-and-stdlib.md), [BIP078](docs/design/04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md)): immutable `def` field-chain flow narrowing (across `if`/`is` and `otherwise`), irrefutable `def`-level tuple and record destructuring (`def (a, b) = ...`, `def Rec(...) = ...`), assignable `.at(idx)` read/write/compound l-values on `array`/`slice`/`list`, `tensor.toArray`/`toList`/`copyTo`, `nothrow` `byte.wrap`/`short.wrap`/`int.wrap` and bounded `toUnsignedInt()`/`toUnsignedLong()`, index-initialized `array` and `list` factories (`array`/`list of T (len, init: val)` / `(len, fn)`), explicit `fill`/`copyOf`/overlap-safe `copyTo`/`equals`/`mismatch`/`copy` bulk ops, `list.toArray`/`list.slice`, direct LE/BE binary read/write methods on `array of byte` and `slice of byte`, core borrowed 1-D `slice of T` (contextual keyword, SROA-scalarized, `chunksMut`/`splitAt`, overlap-safe `copyTo`/`equals`/`mismatch`, canonical 4-way deterministic BLAS-1 `dot`/`axpy`/`scale`), `std/math` `float` (`sqrt`/`sin`/`cos`/`exp`/`log`/`log1p`/`expm1`/`tanh`/`pow`/`rsqrt`/`lerp`)/`fma`/`fastExp` overloads, and `std/parallel` full primitive array overloads plus `forEachChunkMut` and implicit scoped `const borrowed` parallel captures (verified in Lean 4 `ParallelDRF.lean`), backed by canonical C2-vectorizable `for i in lo..<hi` emission, typed JVM local slots, non-escaping `class` & `slice` SROA, and bounded `-O2` constant-argument function cloning (`HirConstClonePass`).
- [x] multi-dimensional `array of (T, d0, d1, ...)` and strided `slice of (T, d0, d1, ...)` ([BIP108](docs/design/04-implemented/bip108_multidimensional-arrays-and-slices.md)): one row-major buffer with the same checked dims as `tensor`, multi-axis `.at(r, c)` and `.slice[Mut](a..<b, _, i)`, zero-copy `sliceAxis`/`select`/`transpose`/`permute`/`reshapeView`, deterministic `gemv`/`ger`/`gemm`, `std/parallel` `forEachSliceMut`/`forEachTileMut`, and zero-copy exchange with `tensor` (`const` coercion, `freeze`, `asSlice`), on the interpreter, the JVM, WebAssembly and the self-hosted tools.
- [x] verified structured parallelism ([BIP043](docs/design/04-implemented/bip043_parallelism.md), [BIP078](docs/design/04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md), verified in Lean 4 under [`formal/`](formal/README.md) per `BIP046-I4`): structural erased `Send` and `Sync` marker interfaces (`ModalKindTable`, `const` + `Send` → `Sync`, curated Java `send`/`sync`/`threadsafe` axioms), pure-by-default `@THREADSAFE` inference with explicit `io`/`volatile`/`mut` opt-in, `calling` forwarding, and pure methods on `Send`/`Sync` interfaces defaulting to `threadsafe`, structured `parallel (def ...) [then (...)]` fork-join with disjoint `move(...)`, non-escaping scoped borrowing of outer `unique` collections, and implicit scoped `const borrowed` captures for `borrowed fn threadsafe` callbacks, portable `std/parallel` combinators (`map`, `mapLong`, `filter`, `reduce` requiring `associative`, `forEach`, `fill`, `mapInPlace`, `forEachMut`, `forEachChunkMut` gated by `AliasHeap.isDeeplyUnique`) backed by `java.base`-only `SpinPool` / `PlatformRuntime` adaptive chunking on JVM/Interpreter (`BIP076-I2`) and deterministic sequential lowering on WebAssembly 3.0, and dogfooded in `examples/raytracer/` and `babble-llm/`.
- [x] "native" functions: `print`/`println`, `assert` (or `suppose`), `import` (Java packages, `std/...`, and Babble `.ba` modules), `same`, `classof`, `move`, `freeze`, `discard`, all 9 scalar conversions (`byte`..`string`), and core collection/array/tuple factories (`array`, `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `tuple`).

Implementation features:

- [x] thread-safe interpreted mode running on the parse tree (`BIP043-I1`): no longer the default, it is the reference implementation the compiler is tested against, and supports multi-threaded `parallel (...)`, `std/parallel`, and `examples/raytracer/raytracer_jvm.ba` renders with per-evaluation stack frames and audited runtime caches.
- [x] compiled mode, the default: scripts lower from the parse tree into a unified enriched typed `HIR` (`org.babblelang.ir.hir`, with `IrEffect`/`AliasClass`, `Narrow`, `Convert`, and `Widen`) decoupled from the parsed AST, pass through a `BIP007`/`BIP016`-gated Nanopass optimizer (`-O1` default, `-O0` to disable: `HirEGraphSimplifyPass` over `org.babblelang.ir.egraph` combining constant folding, strict IEEE-754 algebraic, `idempotent`, and `injective`/`monotone` comparison simplification, intra-module and `babblec` AOT cross-module function/`record`-method & `borrow`-lambda inlining, `ScalarReplacePass` projection beta-reduction / `$unboxed` `borrow` entry points / non-escaping local `record` SROA, `FbipReusePass` in-place reuse for `unique` + `move(...)` collections and mutable `record`s, backward-liveness `@TERMINATING`-aware `HirDcePass`, alias-aware header+body `HirLicmPass`, and `HirPredicateReorderPass`; at `-O2`, `HirSccpPass` (conditional value-range propagation over `[min, max] \ holes` with discrete range-literal derivation, symbolic `0 <= i < arr.size()` array BCE, axiom `nonneg`/`positive`/`nonzero` and intra-/cross-module inferred return bounds, and bounds-driven JVM/WebAssembly 3.0 `div`/`rem`/`validateStep`/bounds-check lowering; [BIP047](docs/design/04-implemented/bip047_scalar-bounds.md)), dominator-scoped `HirAeGraphPass` (backed by a true Cranelift-style acyclic e-graph `AeGraph` + `ScopedHashMap` + `BitwiseRules` + `ConversionRules`, unifying cross-statement algebraic/bitwise rules, `injective`/`monotone` cancellation, GVN/CSE, `idempotent` collapse, `Convert`/`Narrow` folding, alias-aware store-to-load forwarding, and scoped path-sensitive branch equality; [BIP057](docs/design/04-implemented/bip057_cranelift-style-acyclic-egraph.md)), and `PipelineRewritePass` lifting `for`/`list`/`set`/counted-range pipelines into `org.babblelang.ir.egraph` `PIPE_*` E-nodes for joint stream fusion, filter fusion/reordering, map–filter push-down, `injective` `distinct` push-down, `monotone` range clamping/early-exit/whole-range pruning, and `associative` pairwise loop reduction directly on structured `HIR`, alongside `-O2` 2-stage backoff `EGraph` `TENSOR_*` view/algebra/`einsum`/integral-ring rewrites & bit-exact normalization/residual/matmul/log-softmax fusion (`rmsNorm`/`layerNorm`/`softmax`/`addRmsNorm`/`addLayerNorm`/`matmulNT`/`matmulTN`/`matmulBias`/`matmulScale`/`logSoftmax`, Z3-verified in `formal/smt/verify_tensor_rules.py`) + automatic sibling `MATMUL_MULTI` & dual-output residual-norm coalescing (`TensorOptPass`), cross-function TDZ-safe module constant folding, and counted-loop contiguous tensor LICM hoisting ([BIP076](docs/design/04-implemented/bip076_high-level-compiler-and-runtime-optimizations.md), [BIP085](docs/design/04-implemented/bip085_egraph-tensor-equivalence-rules-and-fusion.md), [BIP087](docs/design/04-implemented/bip087_symbolic-shape-tensor-egraph-rules.md)), shared by both JVM and WebAssembly 3.0 — with rewrite rules, `PipelineRules R1`–`R8`, `AlgebraicVerifier`, and `IntBounds`/`ProvenConvert` formally verified via Lean 4 + Z3 SMT + `babble-core` property-bridge tests under [`formal/`](formal/README.md) per [BIP046](docs/design/04-implemented/bip046_formal-verification-strategies.md) / `BIP046-I2`; `RM010`/`RM012`/`RM013`/`RM015`, [BIP014](docs/design/06-archived/bip014_optimization-passes.md), [BIP027](docs/design/06-archived/bip027_tackling-complexity-in-the-compiler.md), [BIP039](docs/design/06-archived/bip039_mir-deorbitation.md), [BIP042](docs/design/04-implemented/bip042_egraph-pipeline-rewrites.md), [BIP045](docs/design/05-reference/bip045_the-optimization-zoo.md), and [BIP061](docs/design/04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md) / [BIP064](docs/design/04-implemented/bip064_zstd-profile-guided-hir-and-jvm-optimizations.md) — retiring stale `checkedType` on static bindings, transitive SROA `classRef` forwarding, HotSpot C2 `< 325 B` codegen tightening & `ExprMeta.nonNull`, nominal JVM descriptors on TDZ-safe `def` and `var` fields + external `ThisFieldAssign` + zero-`unwrap`/void-`null` typed `ArrayOp` (`BIP064-I3`), empty-stack loop OSR normalization (`HirTryNormalize` on `While`/`For`) + `run$N` chunking/`NameCache` + same-module immutable `def` constant folding (`BIP064-I1`), unboxed `Convert` / `IntBounds`-proven `ProvenConvert` + `builtins.ba` `nothrow` conversion overloads + throwing cross-module inlining (`BIP064-I2`), IEEE-754 scalar floating-point comparisons, indexed `for`-over-`list` + `BabbleCompiledObject` + direct `instanceof`, and automatic `$u0` unboxed-record interface/method bridges across JVM & Wasm 3.0) before emitting compact JVM bytecode via `HirEmitter` + `HirSlotAllocator` with JDK 25's `java.lang.classfile` (`JEP 484`, `BIP018-I2a`, zero ASM dependency) (with name reads through caching `invokedynamic` sites from `-O1`, statement-position `valueNeeded` dead-result suppression, `IFNULL`/`IFNONNULL` null-comparison lowering, and `record` methods kept as per-class constants rather than instance fields), behind the same API. Names are resolved at compile time, so variables are JVM locals, compiled classes and records are plain JVM classes extending `java.lang.Object` directly without a runtime base class (`BIP020-D18`) with direct `$new` factories and direct field/method dispatch (`BIP014-I4`), and interfaces are real JVM interfaces with direct `INVOKEINTERFACE` dispatch and exact-signature Java `implements` bridges (`RM003`, §20), other calls and member accesses are `invokedynamic` sites with inline caches (phases 1 to 3 of the [bytecode compiler design](docs/design/06-archived/bip001_bytecode-compiler.md)), Java functional-interface callbacks use cached `LambdaMetafactory` adapters (`RM003`), and static types from `BIP008`/`BIP011` lower all 8 non-nullable JVM primitives (`byte`, `short`, `int`, `long`, `float`, `double`, `bool`, `char`) across locals, closure cells, class fields, arithmetic, comparisons, `$spec` calls, module exports, arrays (`NEWARRAY`/`ANEWARRAY`/`ARRAYLENGTH`/`<X>ALOAD`/`<X>ASTORE`), and resolved Java calls/fields directly to unboxed JVM instructions (`RM001`/`RM005`, §19): up to 6,600x faster than the interpreter in the benchmarks.
- [x] errors found before running: redefined names, misplaced `return`, `this` or `super`, incomplete or conflicting interface implementations, private members reached from outside.
- [x] zero-dependency pure-Java 25 hand-written LL(1)/LL(2) recursive-descent and 18-level Pratt parser producing an immutable sealed-record AST (`org.babblelang.parser` / `org.babblelang.ast`, [docs/GRAMMAR.md](docs/GRAMMAR.md), [BIP015](docs/design/04-implemented/bip015_ast-in-the-front-end.md), [BIP069](docs/design/04-implemented/bip069_grammar-consistency-and-readability.md)), with zero external parser-generator dependencies, `IdentityHashMap` / `IdentityKey` side tables, bounded nesting depth, and full `-Pbatest` `FRONT_END` JaCoCo coverage.
- [x] clean separation between the parsed AST (`org.babblelang.ast`), canonical AST-free `TypedTree` (`org.babblelang.analysis.typed`), `HIR`, and backends (`ArchitectureBoundaryTestCase`).
- [x] [JSR 223](http://www.jcp.org/en/jsr/detail?id=223) support: `javax.script` compatible API.
- [x] interactive mode: a read-eval-print loop over sessions, in both modes and with the type checker, with line editing, history and completion on a terminal, `:type` and `:load` (see [BIP004](docs/design/04-implemented/bip004_repl.md)).
- [x] command line: `java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar [-O0|-O1|-O2] script.ba arguments...` runs a script, and `-keep-alive` continues in the interactive mode.
- [x] ahead-of-time compilation: `-compile [-O0|-O1|-O2] script.ba` writes a jar of the program and the modules it imports, which runs on a plain JRE (see [BIP006](docs/design/04-implemented/bip006_module-sources-and-aot.md)), or with `-target wasm-js` / `-target wasm-bare` (plus optional `-wasm-opt`) compiles directly from target-neutral `HIR` to WebAssembly 3.0 (`WasmGC` with opt-in multi-memory linear memory, Fixed-Width `v128` SIMD, and `Atomics`: zero linear memory on pure-GC modules; `$mem_local` TLSF-lite heap & 1 MiB scratch/shadow stack powering zero-copy JS I/O & Doom framebuffer staging, bit-exact `f32x4`/`f64x2`/`Q8_0` SIMD tensor/BLAS-1 kernels, explicit `std/sys.{LinearMemoryBuffer, LinearAllocator, LinearBumpArena}` with unaligned LE loads on both `wasm-js` and `wasm-bare`, `-O2` escape-analyzed `HirLinearEscapePass` shadow-stack lowering of non-escaping primitive `array of T` & scalarized slices with `try_table` unwind safety, and opt-in `SharedArrayBuffer` `$mem_shared` coordination; plus typed function references, `try_table`/`exnref` exceptions, `return_call` tail calls, closed-world interface bitsets & itables, strictly immutable `record` structs and `BIP034` header `def` fields, `Cell`-free value captures, portable strings/arrays/collections, `axiom wasm.<mod>.<name>` host imports, and automatic `instance.babble.<name>` JS/`Uint8Array`/`boolean` host export wrappers on `-target wasm-js`) with zero new Maven dependencies, `-O1`/`-O2` `.batest.md` parity + `wat` goldens, and byte-identical `examples/raytracer/assets/scene.ppm` rendering on Node.js V8 and browser `<canvas>` (see [BIP025](docs/design/04-implemented/bip025_compile-to-wasm.md), [BIP089](docs/design/04-implemented/bip089_wasm-hybrid-linear-memory-and-simd.md), [BIP104](docs/design/04-implemented/bip104_wasm-js-exports-stdlib-codecs-and-babble-playground-core.md), and [BIP039](docs/design/06-archived/bip039_mir-deorbitation.md)).
- [x] multi-module Maven architecture & `babble-maven-plugin` ([BIP055](docs/design/04-implemented/bip055_multi-module-maven-and-babble-plugin.md), `RM033`): 10-module reactor (`babble-runtime` with `java.base`-only JPMS `module-info.java`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-syntax`, `babble-lsp`, `babble-cli`, standalone `babble-crib`, `babble-maven-plugin`, `babble-tests`) connected through `ServiceLoader` backend SPIs; `babble-maven-plugin` provides `compile`, `test-compile`, `package-jar`, `compile-wasm`, `test`, `format`, and `format-check` goals with Phase A + Phase B reverse-dependency incremental per-module recompilation, filtered project classloading, and `Launcher.open(...)` / `Launcher.loadModule(...)` runtime entry points — dogfooded by standalone Maven projects [`examples/raytracer/pom.xml`](examples/raytracer/pom.xml), [`examples/babblebabble/pom.xml`](examples/babblebabble/pom.xml), and [`babble-zstd/pom.xml`](babble-zstd/pom.xml).
- [x] syntax errors that say what was unexpected, and where.
- [x] unified diagnostics, source spans, demangled stack traces & JVM/Wasm debug info ([BIP062](docs/design/04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md), `RM039`): Rust-style multi-span `DiagnosticRenderer` (`--error-format=rich|plain|json`, `--color=auto|always|never` with `NO_COLOR`, `--max-errors=N`, `--deny-warnings` / `-Werror`, per-pass multi-error accumulation, Levenshtein typo suggestions, cross-module declaration provenance, unclosed-delimiter spans, semantic `E0001`–`E0611` / `W0001`–`W0023` error codes with CI-doctested `--explain <CODE>`); unified demangled multi-frame `BabbleStackTrace` (`-Dbabble.stackTrace=babble|none|full`) with O(1) self tail-call parity across `Interpreter`, JVM (`-O0`/`-O1`/`-O2` with `InlineSite` + JSR-45 SMAP + per-module `<scriptClass>.debug` `[inlined]` reconstruction + `LocalVariableTable` synced with `HirSlotAllocator` verified by live JDWP/JDI), WebAssembly 3.0 (Release `name` subsection `1`, `-dbg` full `name` + zero-dependency Base64-VLQ `.wasm.map` Source Map v3 + `sourceMappingURL` + dense `siteId` spans + cold `babble:env.captureStack` on `wasm-js`), standalone AOT `Launcher` (`RuntimeDiagnosticFormat`), and `WASM_BARE`-clean `babble/syntax/diagnostic.ba` (`babble-syntax`); plus `.batest.md` & `-crib` `diagnostic` and `stacktrace` goldens.
- [x] ErrorProne-inspired static bug & hygiene checks ([BIP066](docs/design/04-implemented/bip066_static-bug-and-hygiene-checks.md), `BIP066-I1`–`I5`): 25 native front-end checks split into provably impossible/spoofing compile errors (`E0005` Unicode bidi control characters, `E0125` `ExposedPrivateType`, `E0234` disjoint `==`/`!=` & `ImpossibleNullComparison`, `E0235` `CollectionIncompatibleType` & `ModifyingCollectionWithItself`, `E0236` `EqualsNaN`, `E0237` `BadShiftAmount`, `E0238` `ComparisonOutOfRange` & `ConstantOverflow`, `E0314` `DeadException` & unused pure expression) and semantic-opt-out hygiene warnings (`W0004` redundant `is`/`?.`/size `>= 0` or `< 0`, `W0006` `ListRemoveAmbiguous`, `W0007` `DuplicateMapKeys`, `W0008` `-0`/`-0L`, `W0009` float literal precision loss, `W0010` `IntLongMath`, `W0011` erroneous bitmask & `XorPower`, `W0012` mixed `and`/`or` & bitwise precedence, `W0013` self-comparison/identity binary/self-assignment with IEEE-754 float exemptions, `W0014` `DuplicateBranches`, `W0015` unreachable code/`finally` throw/uncommented `EmptyCatch`, `W0016`–`W0020` unused/write-only/never-reassigned `var`/unused private/unused generic type parameters, `W0021` `TypeParameterShadowing`, `W0022` `HidingField`, `W0023` swapped positional call arguments & ignored delegating `init` parameters) with zero `@SuppressWarnings` annotations.
- [x] a pure-Babble code formatter (`babble-syntax`): `java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format` (supporting [BIP084](docs/design/04-implemented/bip084_formatter-directives.md) `#@ formatter:off/on` and `#@ keep-sorted:on/off` directives identically on JVM and WebAssembly 3.0).
- [x] `.batest.md` specifications run in every mode (interpret, `-O0`, `-O1`, `-O2`, WebAssembly 3.0), with canonical `HIR` and `wat` goldens, `jvm` names listings (the Java packages, classes, and members a module compiles to), and `babble equivalent` blocks, which state an optimization's result as a hand-written Babble program compiling to the same `HIR` (see [BIP029](docs/design/04-implemented/bip029_batest-v2-and-ir-goldens.md) §3.7).
- [x] the eleven-engine `.batest.md` matrix ([BIP067](docs/design/04-implemented/bip067_eleven-engine-batest-matrix.md)): CI runs every case on the Java interpreter, the JVM and Wasm compilers at `-O0`, `-O1` and `-O2`, `babblebabble` compiled at `-O2` for the JVM and for Wasm, and the Lean Babble Core interpreter and Featherweight verifier, sharded across jobs, with JaCoCo on every engine hosted on the JVM. A case an engine cannot judge declares it in the spec (`# skip <engines>: <reason>`), and `BatestEngineGate` fails on any failure, undeclared or stale skip, or pass count below its ratcheted floor.
- [x] pure-Babble unit test framework (`std/test`, `std/test/host`) & live watch runner ([BIP088](docs/design/04-implemented/bip088_unit-test-framework-and-live-runner.md), `BIP088-I1`–`I6`): Layer-1 `std/test` (`wasm-bare`-clean, zero host imports) with single canonical `export def suite = test.suite(...)` DSL, `Context`-only `t.assert*`/`t.expect*`, `s.each` tables, `s.property` with Hypothesis-style integrated choice-stream shrinking, and `BIP043` `threadsafe` `s.parallel(...)`; Layer-3 `std/test/host` (`tempDir`, `assertSnapshot`/`expectSnapshot`, `runMain`); shared runner in `babble-crib` (`org.babblelang.testrunner.*`) powering `babble -test`, `babble -test --watch`, `babble-crib --watch`, and Maven `babble:test` (Surefire XML + JSON + multi-mode `--parity` across JVM & Wasm 3.0), with recursive `WatchService`, dependency-prioritized full runs, `GET /api/results` (`/results.json`), `GET /api/events` SSE, CSRF-guarded `POST /api/rerun` & path-confined `POST /api/snapshots/update`, and a strict-CSP self-contained HTML dashboard — dogfooded across `examples/doom`, `examples/raytracer`, `babble-zstd`, `babble-llm`, and `babble-tests` stdlib host capability tests.
- [x] a fast, isolated HTTP `.batest.md` runner: standalone `java -jar babble-crib/target/babble-crib-1.0-SNAPSHOT.jar` serves `POST /crib?<options>`, `GET /health`, and `POST /recycle` over `jdk.httpserver` backed by a warm, poison-audited, killable worker JVM pool (~10–50 ms per 4-mode verified trial with automatic cross-mode parity diffing and optional isolated `wasm-O1`/`wasm-O2` execution; see [BIP041](docs/design/04-implemented/bip041_crib-server.md)).
- [x] dual-target Language Server Protocol (LSP 3.17) & read-only MCP server ([BIP086](docs/design/04-implemented/bip086_babble-lsp-and-wasm.md), `BIP086-I1`–`I17`, [BIP095](docs/design/04-implemented/bip095_portable-static-analysis-parity.md), `BIP095-I0`–`I6`): pure-Babble (`WASM_BARE`-clean) resilient parser (`babble/syntax/`), canonical formatter with range formatting (`babble/format/`), and full portable static analyzer across `babble/types/` (Hierarchy-1 types, `BIP047` bounded scalars, `BIP033`/`BIP079` tensors & dims, `BIP099` `sealed interface` ADTs, `init`, Maranget `match`, `BIP066` hygiene), `babble/capabilities/` (`QualTypeAst`, 2×3 capabilities, `ModalKindTable`, `AliasHeap`, `BorrowLiveness`, `CallTransfer`, `parallel` DRF), and `babble/effects/` (pure-by-default effects, `flagset of E`, Bourdoncle WTO fixpoint, flow-sensitive `nothrow`) in `babble-syntax` (shared with `examples/babblebabble`, `babble-cli`, and `babble-maven-plugin`), Salsa-style early-cutoff workspace indexer, Call/Type Hierarchies, `BIP088` test CodeLens, rich quick fixes, offline `explain-bundle.json`, LSP 3.17 protocol & 9-tool hardened read-only MCP server in `babble-lsp/`, compiled at `-O2` to both JVM bytecode (`babble -lsp` / `babble -mcp` enriched asynchronously with the `babble-core` oracle and Java interop) and WebAssembly 3.0 `WasmGC` (`babble-lsp.wasm` running in Node.js 24, the self-hosted MIT CodeMirror 6 `examples/babblebabble` playground with semantic tokens & drift-tested keywords, and the universal desktop + `vscode.dev` extension under `editors/vscode/`).
- [x] fast coverage probes & suite baselines in `-crib`: `POST /crib?probe=Class:line` (also `File.java:line`, `Class::method`, `Class:line:br`, and `babble.std.<mod>.ba:line[:br]`) reports in milliseconds whether each case reached given Java or stdlib source lines, methods, or branch arms, in each mode, and whether the `-Pbatest` coverage gate would credit them, through non-suspending one-shot JDWP breakpoints; optional `probeBaseline=<glob>` (relative to `--root`, backed by a file-fingerprinted cache cleared on `POST /recycle`) credits `:br` probes strictly over suite-missed arms and flags already-covered targets (see [BIP041](docs/design/04-implemented/bip041_crib-server.md) §9, `BIP041-I5`–`I6`).
- [x] escape fuzzing of the checker and the compiler (`BIP032`): seeded random programs, laundering attacks and mutants of the spec corpus, run in the interpreter, at `-O0`/`-O1`/`-O2` and on Wasm, with minimized `.batest.md` reproducers. A short fixed-seed run is part of `mvn test`; `mvn -Pescape -pl babble-tests exec:exec@escape-soak -Descape.seconds=300 -Descape.seed=7` (after `mvn install -DskipTests`) runs longer
- [x] a static HTTP dev server: `java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server [-b addr] [-p port] [-d dir] [-o none|info|verbose] [dir]` wraps the JDK's `SimpleFileServer` (`jdk.httpserver`), accepting relative directories and serving `.html`, `.js`, `.mjs`, `.wasm`, and other web assets with proper MIME types for browser WebAssembly demos.
- [x] sound Babble core: canonical AST-free `TypedTree`, finite-height `AliasHeap`, and 2×3 reference capabilities ([BIP053](docs/design/04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md), `RM036`, `BIP053-I1`–`I3`): transitively AST-free `org.babblelang.analysis.typed` and `org.babblelang.analysis.model` powering all front-end analyzers and `HirBuilder`, shared `StructuredFlow` fixpoint helper, backward `Liveness`, points-to/region `AliasHeap` with recency abstraction, `Liveness`-driven closure pinning, sound strong field and constant-index updates, `mut` havoc, and sound `mayAlias` `for`-loop certification, plus the unified 2×3 `{const, mut} × {unique, borrowed, shared}` capability grid (`Capability`, `QualType`, `BorrowLiveness`, `JavaCapabilityEnv`, optional `borrowed`/`const` keywords, type-side capability words, viewpoint adaptation, and `AliasHeap`-gated `freeze`, retiring `frozen`, `Type.Frozen`, `Bridge 3`, `readOnlyNarrowedNodes`, and pre-name `paramModifier`).
- [x] `babblebabble`, a 100% portable pure-Babble interpreter ([BIP035](docs/design/04-implemented/bip035_babblebabble.md), `BIP035-I1`–`I6`, [BIP095](docs/design/04-implemented/bip095_portable-static-analysis-parity.md), `BIP095-I0`–`I6`, [BIP104](docs/design/04-implemented/bip104_wasm-js-exports-stdlib-codecs-and-babble-playground-core.md); standalone dogfood Maven project in [`examples/babblebabble/pom.xml`](examples/babblebabble/pom.xml) via `BIP055-I4`): `WASM_BARE`-clean core modules (`examples/babblebabble/src/main/babble/babblebabble/`, zero `java.*` imports, dogfooding `std/text`, `std/json`, `BIP056` `enum`s, and `BIP059` `tuple`s) consuming `babble-syntax`'s shared resilient parser (`babble/syntax/`), full portable static analyzer (`babble/{types,capabilities,effects}/`), and `babble/syntax/diagnostic.ba` multi-span renderer, plus a tree-walking evaluator pre-compiled at `-O2` by `babble-maven-plugin` and wired into `babble.mode=babblebabble` via `SelfHostedEngineBackend`; achieves 100% parse parity with the Java parser, 0 divergences across portable `.batest.md` specs with exact golden diagnostic enforcement (`4,002` JVM / `3,988` Wasm `BIP067` floors), byte-identical `examples/raytracer/raytracer_ppm.ba` PPM rendering, Level-2 meta-circular "`babblebabblebabble`" self-hosting, and zero-modification `babble:compile-wasm` browser IDE compilation (`examples/babblebabble/playground.html` + pure-Babble `playground-core.wasm` served via `-dev-server`).

Planned features
----------------

Language features:

- [x] better, more user-friendly error reports (`RM039`, [BIP062](docs/design/04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)).
- [ ] structural object types.
- [ ] destructuring definitions: `def (Circle, unit) = import("shapes.ba")` binds the named members of
  a module or an object, instead of one `def` per name.
- [ ] `yield` keyword: transform functions/method into iterators.

TODO: lessons from the ray tracer
---------------------------------

Writing [the ray tracer](examples/raytracer/README.md) showed where Babble gets in the way. In rough
order of how much each would improve that code:

- [x] unary minus: `-x` and `-1.0` had to be written `0 - x` and `0 - 1.0`.
- [x] operator methods (now also overloaded via `BIP021-I6`): `a + b * t` and `u * v` both call `Vec3.times` (overloaded for scalar scaling and component-wise multiplication), so vector maths doesn't read `a.plus(b.times(t))` or `u.mul(v)`.
- [x] members of Java values returned by Java calls: only objects constructed in Babble accepted
  method calls, so `list.get(0).size()` or `Runtime.getRuntime().availableProcessors()` failed with
  `Not a scope`. This is why the ray tracer had its own linked list. Any Java object now has its
  methods, however it was obtained, and the type checker follows chained calls: the ray tracer
  uses pure-Babble `list of Hittable` (and `java.util.ArrayList` works directly too).
- [x] static fields of Java classes: `java.lang.Math.PI` or `BufferedImage.TYPE_INT_RGB` were
  not reachable, so the ray tracer computed π as `Math.acos(0 - 1)` and passed a bare `1`. They
  are now, with their types, as are the public fields of Java objects.
- [ ] bare names for a class's own members in its body, or at least for `def` header parameters:
  a plain header parameter can be read as `x` in the body, a `def` one only as `this.x`.
- [x] `for` loops over collections, iterators, arrays, and custom Babble iterables (`RM009`, [BIP013](docs/design/04-implemented/bip013_iterators.md)).
- [x] `else if`, without nesting a block: `else ( if … then ( … ) else ( … ) )`.
- [x] `break` (`break expr`) and `continue` in `while` and `for` loops (`RM009`, [BIP013](docs/design/04-implemented/bip013_iterators.md)).
- [x] compound assignment: `+=`, `-=`, `*=`, `/=`, on variables and members, calling operator
  methods on instances. The ray tracer's counters and accumulators use them.
- [x] number conversions: `int(x)` and `double(x)`, instead of
  `Math.toIntExact(Math.round(Math.floor(x)))` or a binary decomposition in Babble.
- [x] line continuation before `.` and `?.`, to break long method chains across lines: a line may start
  with `.` or `?.`, continuing the expression above it.
- [x] importing other Babble files: `export` and `import("file.ba")`.
- [x] parse errors with a line, a column and a message: a syntax error such as using the keyword
  `object` as a name was reported as a bare `ParseCancellationException`. It is now
  `Syntax error: unexpected 'object'`, at its line and column.
- [x] command-line launcher: a `main` class in the jar to run a `.ba` file, with script arguments,
  instead of a launcher per project: `java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar script.ba arguments...`,
  see *Building and running*. The ray tracer runs that way, and its launchers are gone.
- [x] thread safety ([BIP043](docs/design/04-implemented/bip043_parallelism.md)): `Interpreter` keeps evaluation state per-thread (`BIP043-I1`), runtime caches are audited, `Send`/`Sync` and `@THREADSAFE` enforce Data-Race Freedom statically across `parallel (...)` and `std/parallel` (verified in Lean 4, `BIP046-I4`), and multi-threaded `raytracer_jvm.ba` renders run identically in both interpreted and compiled modes.
- [x] unboxed arithmetic for typed code: `RM001` lowers non-nullable `int`, `double`, and `bool` locals,
  closure cells, class fields, arithmetic, comparisons, `$spec` calls, and statically resolved Java calls
  directly to primitive/direct bytecode (`argon` drops from 59.3 s to 46.1 s; cross-object `obj.x` unboxing
  and scalarized `value class` allocation remain for later optimizations).

License
-------

Babble is licensed under the [Apache License v2.0 with LLVM Exceptions](LICENSE)
(SPDX: `Apache-2.0 WITH LLVM-exception`). The exceptions mean that the copy of the Babble runtime
that `babblec` embeds into a compiled program's jar can be redistributed with that program without
the attribution and notice requirements of sections 4(a), 4(b) and 4(d) of the Apache License.
