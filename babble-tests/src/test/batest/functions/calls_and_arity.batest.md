# Function calls, first-class functions, arity checks, call-site inference, and TypedCallCache

References: BIP001 (calls), BIP008 (P7 call-site inference), BIP021 (optional params), TypedCallCache

```babble
# babble preamble
def dyn = fn (v: any): any -> ( v )
def callIntOpt = fn (func: fn (x: int): int?, v: int): int? -> ( func(v) )
```

## Case 1

```babble
def applyTwice = fn (f: fn (n: int): int, x: int): int -> ( f(f(x)) )
def inc = fn (n: int): int -> ( n + 1 )
def immediate = (fn (x: int): int -> ( x * 3 ))(7)
assert(applyTwice(inc, 10) == 12)
assert(immediate == 21)
```

## Explicit output test: void-returning println evaluates to null

```babble
# skip verifier-lean: outside the fragment: comparison with null
def ping = fn io (): any? -> ( println("pong") )
def r = ping()
assert(r == null)
```

```stdout
pong
```

## Error: Missing parameter: b

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def add = fn (a: int, b: int): int -> ( a + b )
print(add(1))
```

```diagnostic
error[E0220]: Missing parameter: b
  --> <input>:4:7
   |
 4 | print(add(1))
   |       ^^^^^^
```

## Error: Too many parameters: 1 declared, 2 given

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def id = fn (a: int): int -> ( a )
print(id(1, 2))
```

```diagnostic
error[E0220]: Too many parameters: 1 declared, 2 given
  --> <input>:4:7
   |
 4 | print(id(1, 2))
   |       ^^^^^^^^
```

## Error: 42 is not callable

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
print(42())
```

```diagnostic
error[E0214]: 42 is not callable
  --> <input>:3:7
   |
 3 | print(42())
   |       ^^^^
```

## Error: func is not callable

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def callAny = fn (func: any) -> ( func(1) )
print(callAny(dyn(42)))
```

```diagnostic
error[E0214]: func is not callable
  --> <input>:3:35
   |
 3 | def callAny = fn (func: any) -> ( func(1) )
   |                                   ^^^^^^^
```

## BIP008-I7 call-site parameter inference widens int call to double

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: classof
def mul2 = fn (x) -> ( x * 2 )
assert(mul2(3) == 6.0)
assert("" + classof(mul2(3)) == "java.lang.Double")
assert(mul2(1.5) == 3.0)
```

## Error: Not a number: x

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def mul2 = fn (x) -> ( x * 2 )
print(mul2("bad"))
```

```diagnostic
error[E0208]: Not a number: x
  --> <input>:3:24
   |
 3 | def mul2 = fn (x) -> ( x * 2 )
   |                        ^
```

## Error: Type error: expected int, got string

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def add1 = fn (x) -> ( x + 1 )
assert(add1(2) == 3)
print(add1("bad"))
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:5:12
   |
 5 | print(add1("bad"))
   |            ^^^^^
```

## Non-primitive ($direct-only, hasSpec == false) optional params and recursive default

```babble
# skip verifier-lean: outside the fragment: default arguments
def join = fn (a: string, b: string = "!"): string -> ( a + b )
def repeat = fn (s: string, n: int = 2): string -> ( if n <= 0 then ( "" ) else ( s + recurse(s, n - 1) ) )
assert(join("hi") == "hi!" and join("yo", "?") == "yo?" and repeat("a") == "aa")
```

## Non-primitive ($direct-only) recursion with Java reference type

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder.length
def noPrimRec = fn io (s: string): string -> (
    if java.lang.StringBuilder(s).length() >= 3 then ( s ) else ( recurse(s + "x") )
)
assert(noPrimRec("z") == "zxx")
```

## TypedCallCache compatibleSpec return/param mismatch and megamorphic (>4 callees) at one call site

```babble
# skip interpreter-lean: unsupported: 'list'
def f0 = fn (x: int): int -> ( x + 1 )
def f1 = fn (x: int?): int? -> ( if x == null then ( 0 ) else ( x + 2 ) )
def f2 = fn (x: int): int? -> ( x + 3 )
def f3 = fn (x: int): int? -> ( x + 4 )
def f4 = fn (x: int): int? -> ( x + 5 )
def f5 = fn (x: int): int? -> ( x + 6 )
var t = 0
for f in (list of fn (int): int?).of(f0, f1, f2, f3, f4, f5, f0) do ( t += callIntOpt(f, 1)! )
assert(t == 29)
```

## Function value string representation and contravariant nullable parameter widening

```babble
# skip verifier-lean: Featherweight stuck on an operator on operands outside its types
def f0 = fn (x: int): int -> ( x + 1 )
def widenParam = fn (func: fn (x: int): int, v: int): int -> ( func(v) )
def gNullable = fn (x: int?): int -> ( if x == null then ( 0 ) else ( x + 10 ) )
assert("" + f0 == "function f0")
assert(widenParam(gNullable, 5) == 15)
```

## Dynamic bound method calls through TypedCallCache (IS_BOUND_METHOD / incompatible spec)

```babble
# skip verifier-lean: outside the fragment: default arguments
def C = class (def base: int) (
    def fInt = fn (x: int): int -> ( this.base + x )
    def fOpt = fn (x: int, d: int = 5): int -> ( this.base + x + d )
    def fStr = fn (s: string): string -> ( s + this.base )
)
def c = C(10)
def dF = c.fInt; def dO = c.fOpt; def dS = c.fStr
def box: fn (int): int? = dF
assert(dF(2) == 12 and dO(3) == 18 and dS("v=") == "v=10" and box(4) == 14)
```

## Bound closure (IS_BOUND_FUNCTION) through TypedCallCache with exact and widened return types

```babble
def fOuter = fn (a: int) -> (
    def inner = fn (x: int): int -> ( a + x )
    inner
)
def g1 = fOuter(10)
def g2: fn (x: int): int? = fOuter(20)
assert(callIntOpt(g1, 1) == 11)
assert(callIntOpt(g2, 2) == 22)
```

## Error: Missing parameter: c

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
assert()
```

```diagnostic
error[E0220]: Missing parameter: c
  --> <input>:3:1
   |
 3 | assert()
   | ^^^^^^^^
```

## Error: Too many parameters: 2 declared, 3 given

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
assert(true, "a", "b")
```

```diagnostic
error[E0220]: Too many parameters: 2 declared, 3 given
  --> <input>:3:1
   |
 3 | assert(true, "a", "b")
   | ^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected bool, got any

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def v: any = 123
assert(v)
```

```diagnostic
error[E0201]: Type error: expected bool, got any
  --> <input>:4:8
   |
 4 | assert(v)
   |        ^
```

## Error: Missing parameter: b (2)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
print(same(1))
```

```diagnostic
error[E0220]: Missing parameter: b
  --> <input>:3:7
   |
 3 | print(same(1))
   |       ^^^^^^^
```
