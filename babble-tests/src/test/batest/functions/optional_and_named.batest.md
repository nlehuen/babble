# Sound optional parameters (= ...), static named argument binding, keyword-only (...), and $spec mask fallback

References: BIP021 (D2/D3/D4/D22/D23, §2.2)

```babble
# babble module=m1.ba
export def OptIface = interface (
    def calc: fn (a: int, b: int = ..., ..., scale: int = ...): int
)
export def OptImpl = class () implements OptIface (
    def calc = fn (x: int, y: int = 3, ..., factor: int = 2): int -> ( (x + y) * factor )
)
export def helper = fn (a: int, ..., b: int = 10): int -> ( a + b )
```

## Error: Type error: expected (x: int, y: int = ...): int, got (x: int, y...

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f: fn (x: int, y: int = ...): int = fn (x: int, y: int): int -> ( x + y )
println(f(1))
```

```diagnostic
error[E0222]: Type error: expected (x: int, y: int = ...): int, got (x: int, y: int): int
  --> <input>:1:41
   |
 1 | def f: fn (x: int, y: int = ...): int = fn (x: int, y: int): int -> ( x + y )
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected (x: int, y: int = ...): int, got (x: int, y... (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (
    def m: fn (x: int, y: int = ...): int
)
def C = class () implements I (
    def m = fn (x: int, y: int): int -> ( x + y )
)
```

```diagnostic
error[E0222]: Type error: expected (x: int, y: int = ...): int, got (x: int, y: int): int
  --> <input>:5:5
   |
 5 |     def m = fn (x: int, y: int): int -> ( x + y )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Renamed parameter on function value binds by static type (BIP021 §2.2 (d))

```babble
# skip interpreter-lean: unsupported: named argument resolved through a function type
def f: fn (x: int, y: int = ...): int = fn (a: int, b: int = 10): int -> ( a * 100 + b )
assert(f(x: 3) == 310)
assert(f(y: 7, x: 3) == 307)
assert(f(3, y: 7) == 307)
```

## Renamed parameter on interface method binds by static type (BIP021 §2.2 (e))

```babble
# skip interpreter-lean: unsupported: named argument resolved through a function type
def I = interface (
    def m: fn (x: int, y: int = ...): int
)
def C = class () implements I (
    def m = fn (a: int, b: int = 5): int -> ( a * 10 + b )
)
def i: I = C()
assert(i.m(x: 2) == 25)
assert(i.m(y: 9, x: 2) == 29)
```

## Error: Required parameter after an optional one: b

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (a: int = 1, b: int): int -> ( a + b )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: Required parameter after an optional one: b
  --> <input>:1
   |
 1 | def f = fn (a: int = 1, b: int): int -> ( a + b )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Required parameter after an optional one: b (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (a: int = 1, b: int)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: Required parameter after an optional one: b
  --> <input>:1
   |
 1 | def C = class (a: int = 1, b: int)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Required parameter after an optional one: b (3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f: fn (a: int = ..., b: int): int = fn (a: int = 1, b: int = 2): int -> ( a + b )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: Required parameter after an optional one: b
  --> <input>:1
   |
 1 | def f: fn (a: int = ..., b: int): int = fn (a: int = 1, b: int = 2): int -> ( a + b )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Named argument out of position: b

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (a: int, b: int, c: int): int -> ( a + b + c )
f(b: 2, 1, 3)
```

```diagnostic
error[E0220]: Named argument out of position: b
  --> <input>:2:1
   |
 2 | f(b: 2, 1, 3)
   | ^^^^^^^^^^^^^
```

## Positional argument after in-position named argument is allowed (BIP021-D23)

```babble
# skip interpreter-lean: stuck: missing argument c
def f = fn (a: int, b: int, c: int): int -> ( a * 100 + b * 10 + c )
assert(f(a: 1, 2, 3) == 123)
assert(f(1, b: 2, 3) == 123)
```

## Error: Parameter given twice: a

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (a: int, b: int): int -> ( a + b )
f(1, a: 2)
```

```diagnostic
error[E0201]: Parameter given twice: a
  --> <input>:2:1
   |
 2 | f(1, a: 2)
   | ^^^^^^^^^^
```

## Error: Parameter given twice: a (2)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (a: int, b: int): int -> ( a + b )
f(a: 1, a: 2)
```

```diagnostic
error[E0201]: Parameter given twice: a
  --> <input>:2:1
   |
 2 | f(a: 1, a: 2)
   | ^^^^^^^^^^^^^
```

## Error: Too many parameters: 1 declared, 2 given

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (a: int, ..., b: int): int -> ( a + b )
f(1, 2)
```

```diagnostic
error[E0220]: Too many parameters: 1 declared, 2 given
  --> <input>:2:1
   |
 2 | f(1, 2)
   | ^^^^^^^
```

## Error: Type error: expected (a: int, b: int): int, got (a: int, ..., b ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f: fn (a: int, b: int): int = fn (a: int, ..., b: int): int -> ( a + b )
```

```diagnostic
error[E0222]: Type error: expected (a: int, b: int): int, got (a: int, ..., b: int): int
  --> <input>:1:35
   |
 1 | def f: fn (a: int, b: int): int = fn (a: int, ..., b: int): int -> ( a + b )
   |                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Positional callee satisfies keyword-only function type

```babble
# skip interpreter-lean: unsupported: named argument resolved through a function type
def f: fn (a: int, ..., b: int = ...): int = fn (x: int, y: int = 20): int -> ( x + y )
assert(f(3) == 23)
assert(f(3, b: 4) == 7)
assert(f(b: 5, a: 6) == 11)
```

## Evaluation order preserved left-to-right when named arguments are reordered

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def sb = java.lang.StringBuilder()
def log = fn io (s: string, v: int): int -> ( sb.append(s); v )
def calc = fn (a: int, b: int, c: int = 0): int -> ( a * 100 + b * 10 + c )
def r = calc(c: log("c", 3), b: log("b", 2), a: log("a", 1))
assert(sb.toString() == "cba")
assert(r == 123)
```

## Case 16

```babble
# skip interpreter-lean: virtual modules
def m = import("m1.ba")
def obj: m.OptIface = m.OptImpl()
assert(obj.calc(4) == 14)
assert(obj.calc(4, 5) == 18)
assert(obj.calc(scale: 10, a: 2) == 50)
assert(obj.calc(b: 6, a: 1, scale: 3) == 21)
assert(m.helper(5) == 15)
assert(m.helper(5, b: 7) == 12)
```

## REPL session persistence of optional and keyword-only signatures

```babble
# babble session
# skip wasm, interpreter-babble-wasm-o2: session case (no Wasm REPL)
# skip interpreter-lean: session
def f = fn (a: int, b: int = 10, ..., c: int = 100): int -> ( a + b + c )
```

```babble
# babble session
assert(f(1) == 111)
assert(f(1, 2) == 103)
assert(f(1, c: 200) == 211)
assert(f(c: 300, a: 5) == 315)
```

## 33 optional parameters (exceeds 32-bit $spec mask, exercises boxed fallback)

```babble
# skip verifier-lean: outside the fragment: named arguments
def big = fn (
    a = 1, b = 1, c = 1, d = 1, e = 1, f = 1, g = 1, h = 1, i = 1, j = 1, k = 1,
    l = 1, m = 1, n = 1, o = 1, p = 1, q = 1, r = 1, s = 1, t = 1, u = 1, v = 1,
    w = 1, x = 1, y = 1, z = 1, A = 1, B = 1, C = 1, D = 1, E = 1, F = 1, G = 1
) -> (
    a+b+c+d+e+f+g+h+i+j+k+l+m+n+o+p+q+r+s+t+u+v+w+x+y+z+A+B+C+D+E+F+G
)
assert(big() == 33)
assert(big(G: 20, a: 10) == 61)
```

## Interface with optional parameters implemented by class with extra optional parameters (remapMask)

```babble
# skip verifier-lean: outside the fragment: named arguments
def Adder = interface (
    def add: fn (a: int, b: int = ...): int
)
def Plus = class () implements Adder (
    def add = fn (a: int, b: int = 10, c: int = 100): int -> ( a + b + c )
)
def run = fn (x: Adder) -> (
    assert(x.add(1) == 111)
    assert(x.add(1, 2) == 103)
    assert(x.add(b: 5, a: 2) == 107)
)
run(Plus())
```

## Indirect function calls with optional parameters (monomorphic & polymorphic call sites)

```babble
# skip verifier-lean: outside the fragment: default arguments
def f1 = fn (a: int, b: int = 10): int -> ( a + b )
def f2 = fn (a: int, b: int = 20, c: int = 100): int -> ( a + b + c )
def invoke = fn (f: fn (a: int, b: int = ...): int): string -> (
    "" + f(1) + ":" + f(1, 2)
)
assert(invoke(f1) == "11:3")
assert(invoke(f2) == "121:103")
```

## assert with explicit null message

```babble
# skip verifier-lean: outside the fragment: assert with a computed message
assert(false, null)
```

```error
Assertion failed: false
```

## Class and record with keyword-only parameters (ClassShape keywordOnlyStart encode/decode)

```babble
# skip interpreter-lean: unsupported: keyword-only parameters
def Box = class (def a: int, ..., def b: int = 10, def c: string = "ok")
def Pt = record (x: int, ..., y: int = 5)
def b1 = Box(1)
def b2 = Box(2, c: "hi", b: 20)
assert(b1.a == 1 and b1.b == 10 and b1.c == "ok")
assert(b2.a == 2 and b2.b == 20 and b2.c == "hi")
assert(string(Pt(3)) == "Pt(x: 3, y: 5)")
assert(string(Pt(3, y: 9)) == "Pt(x: 3, y: 9)")
```

## Dependent default parameter evaluation with positional and named calls

```babble
# skip verifier-lean: outside the fragment: named arguments
def fmt = fn (a: int, b: int = 10, c: int = a + b): string -> (
    "" + a + ":" + b + ":" + c
)
assert(fmt(1) == "1:10:11")
assert(fmt(1, 2) == "1:2:3")
assert(fmt(1, 2, 3) == "1:2:3")
assert(fmt(c: 99, a: 2) == "2:10:99")
assert(fmt(5, c: 20) == "5:10:20")
```

## Function with defaulted parameters passed through a higher-order function parameter

```babble
# skip verifier-lean: outside the fragment: default arguments
def invoke = fn (func: fn (x: int, y: int, z: int): string): string -> (
    func(10, 20, 30)
)
def fmt = fn (a: int = 1, b: int = 2, c: int = 3): string -> ( "" + a + "-" + b + "-" + c )
assert(invoke(fmt) == "10-20-30")
```

## Unknown named argument reports no such parameter

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (a: int, b: int = 1): int -> ( a + b )
print(f(1, z: 2))
```

```diagnostic
error[E0220]: No such parameter: z
  --> <input>:2:7
   |
 2 | print(f(1, z: 2))
   |       ^^^^^^^^^^
```

## Omitting required parameter when using named argument reports missing parameter

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (a: int, b: int, c: int = 5): int -> ( a + b + c )
print(f(a: 1))
```

```diagnostic
error[E0220]: Missing parameter: b
  --> <input>:2:7
   |
 2 | print(f(a: 1))
   |       ^^^^^^^
```

## Function with defaulted trailing parameter satisfies shorter function type

```babble
# skip verifier-lean: outside the fragment: default arguments
def f = fn (a: int, b: int = a * 2): int -> ( a + b )
def indirect: fn (a: int): int = f
assert(indirect(4) == 12)
```

## Two-required-parameter function rejected for one-parameter function type

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (a: int, b: int): int -> ( a + b )
def indirect: fn (a: int): int = f
```

```diagnostic
error[E0201]: Type error: expected (a: int): int, got (a: int, b: int): int
  --> <input>:2:34
   |
 2 | def indirect: fn (a: int): int = f
   |               ---------------- expected type declared here
   |                                  ^
```

## Interface super call with optional and named arguments

```babble
# skip verifier-lean: outside the fragment: default arguments
def Greeter = interface (
    def withDefault = fn (a: int, b: int = 5): int -> ( a * 10 + b )
)
def Loud = class () implements Greeter (
    def withDefault = fn (a: int, b: int = 9): int -> (
        super(Greeter).withDefault(b: b, a: a) + 100
    )
)
def lg: Greeter = Loud()
assert(lg.withDefault(2) == 129 and lg.withDefault(2, 3) == 123)
```

## Safe call with optional and named arguments

```babble
# skip interpreter-lean: unsupported: named argument resolved through a function type
def Greet = interface (
    def greet: fn (target: string, pre: string = ...): string
)
def Hi = class () implements Greet (
    def greet = fn (who: string, h: string = "Hello"): string -> ( h + ", " + who + "!" )
)
def g1: Greet? = Hi(); def g0: Greet? = null
assert(g1?.greet(target: "safe") == "Hello, safe!")
assert(g0?.greet(target: "safe") == null)
```

## Captured Cell parameter with forward reference in default expression

```babble
# skip interpreter-lean: stuck: No such name: c
def capDefault = fn (a: int, b: fn (): int = fn (): int -> ( c ), c: int = a + 5): int -> (
    b()
)
assert(capDefault(10) == 15)
```

## All keyword-only parameters and optional positional before ellipsis

```babble
# skip interpreter-lean: unsupported: keyword-only parameters
def tag = fn (..., name: string, value: string = "1"): string -> ( name + "=" + value )
assert(tag(name: "k") == "k=1" and tag(value: "v", name: "k") == "k=v")

def span = fn (start: int = 0, ..., stop: int, step: int = 1): int -> (
    int((stop - start) / step)
)
assert(span(stop: 10) == 10 and span(2, stop: 10, step: 2) == 4)
```
