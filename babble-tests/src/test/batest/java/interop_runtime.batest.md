# Shared runtime & Java interop behaviors: JavaClass, JavaTypes, Operators, Values, Types, TypedCallCache

References: BIP002 (object model), BIP008 (static typing), BIP011 (core types)
Anti-folding helper: erases static type to `any` so runtime paths execute under -O1

```babble
# babble preamble
def dyn = fn (v: any): any -> ( v )
```

## Case 1

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: char literal
# skip wasm: not portable: java.util.HashMap
def box: mut java.util.Map of (string, any?) = java.util.HashMap()
box.put("k", 42)
assert(box.get("k") == 42)
assert(java.lang.String("abc").charAt(0) == 'a')
```

## Error: Type error: expected int, got null

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
# skip wasm: not portable: java.lang.Integer.getInteger
def v: int = java.lang.Integer.getInteger("babble.nonexistent.prop")!
assert(v == 0)
```

```error
Type error: expected int, got null
```

## Error: java.lang.NullPointerException

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Objects.requireNonNull
def bad = fn io () -> ( java.util.Objects.requireNonNull(null) )
bad()
```

```error
java.lang.NullPointerException
```

## Error: java.lang.NumberFormatException: For input string: "notanumber"

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Integer.parseInt
def bad = fn io () -> ( java.lang.Integer.parseInt("notanumber") )
bad()
```

```error
java.lang.NumberFormatException: For input string: "notanumber"
```

## Error: Not comparable: dyn(C()) and dyn(C())

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class ()
dyn(C()) < dyn(C())
```

```diagnostic
error[E0232]: Not comparable: dyn(C()) and dyn(C())
  --> <input>:3:1
   |
 3 | dyn(C()) < dyn(C())
   | ^^^^^^^^^^^^^^^^^^^
```

## Error: Not a number: dyn("abc")

```babble
# skip interpreter-lean: expects a front-end error
-dyn("abc")
```

```diagnostic
error[E0208]: Not a number: dyn("abc")
  --> <input>:2:2
   |
 2 | -dyn("abc")
   |  ^^^^^^^^^^
```

## Error: Not comparable: dyn(1) and dyn(2)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
dyn(1) < dyn(2)
```

```diagnostic
error[E0232]: Not comparable: dyn(1) and dyn(2)
  --> <input>:2:1
   |
 2 | dyn(1) < dyn(2)
   | ^^^^^^^^^^^^^^^
```

## Case 8

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def A = class ()
def B = class ()
def o1 = java.lang.StringBuilder("a")
def o2 = java.lang.StringBuilder("a")
assert(A == A)
def aCls: any = A
def strCls: any = java.lang.String
assert(aCls != B)
assert(same(o1, o1))
assert(not same(o1, o2))
assert(java.lang.String == java.lang.String)
assert(strCls != java.lang.Integer)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('A')
  --> <input>:6:8
   |
 6 | assert(A == A)
   |        ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('java.lang.String')
  --> <input>:12:8
   |
12 | assert(java.lang.String == java.lang.String)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both sides of '==' are identical
```

## Case 9

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def sb = java.lang.StringBuilder("hello")
def getLen: fn io (): int = sb.length
def appStr: fn io (s: string): java.lang.StringBuilder = sb.append
def appInt: fn io (n: int): java.lang.StringBuilder = sb.append
appStr("!")
appInt(7)
assert(getLen() == 7 and sb.toString() == "hello!7")
```

## Case 10

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def sb = java.lang.StringBuilder("a")
def appBool: fn io (b: bool): java.lang.StringBuilder = sb.append
def appDbl: fn io (d: double): java.lang.StringBuilder = sb.append
appBool(true)
appDbl(2.5)
assert(sb.toString() == "atrue2.5")
```

## Case 11

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'string'
# skip wasm: not portable: java.util.ArrayList
def C = class (def n: int) (
    def toString = fn (): string -> ( "C" + this.n )
)
def objList: mut java.util.List of any? = java.util.ArrayList()
objList.add(C(9))
objList.add(C)
objList.add(fn (x: int) -> ( x ))
assert(string(objList.get(0)) == "C9")
assert(objList.size() == 3)
```

## Error: Type error: expected string, got int

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
# skip wasm: not portable: java.*
def parse: fn io (s: string): int = java.lang.Integer.parseInt
def s = dyn(123)
parse(s as string)
```

```error
Type error: expected string, got int
```

## Case 13

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.StreamTokenizer
def tk = java.io.StreamTokenizer(java.io.StringReader("1"))
assert(java.io.StreamTokenizer.TT_EOF == -1)
assert(tk.TT_WORD == -3)
```

## Case 14

```babble
# skip interpreter-lean: unsupported: 'double'
assert(double(42) == 42.0)
assert(int("99") == 99)
assert(int(3.9) == 3)
```

## Case 17

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.io.StreamTokenizer
def st = java.io.StreamTokenizer(java.io.StringReader("1"))
st.nval = 3.5
st.sval = "abc"
assert(st.nval == 3.5)
assert(st.sval == "abc")
```

## Error: Not a scope: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x = dyn(42)
x.foo
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:3:1
   |
 3 | x.foo
   | ^^^^^
```

## Error: Member used before definition: v

```babble
def Esc = class () (
    def read = fn (e: Esc): int -> ( e.v )
    def a = this.read(this)
    def v: int = 1
)
Esc()
```

```error
Member used before definition: v
```

## Megamorphic TypedCallCache fallback: >4 distinct functions at one typed call site

```babble
# skip interpreter-lean: unsupported: 'list'
def fs = list.of(
    fn (x: int): int -> ( x + 0 ),
    fn (x: int): int -> ( x + 1 ),
    fn (x: int): int -> ( x + 2 ),
    fn (x: int): int -> ( x + 3 ),
    fn (x: int): int -> ( x + 4 ),
    fn (x: int): int -> ( x + 5 )
)
var sum = 0
for f in fs do ( sum += f(10) )
assert(sum == 75)
```

## Case 21

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def A = class (_: int)
def B = class (_: int)
def a = A(1)
def b = B(1)
def aAny: any = a
def strCls: any = java.lang.String
assert(a == a)
assert(aAny != b)
assert(aAny != "x")
assert(java.lang.String == java.lang.String)
assert(strCls != java.lang.Integer)
assert(strCls != "s")
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('a')
  --> <input>:8:8
   |
 8 | assert(a == a)
   |        ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('java.lang.String')
  --> <input>:11:8
   |
11 | assert(java.lang.String == java.lang.String)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both sides of '==' are identical
```

## Error: Type error: expected string, got Foo

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def Foo = class ()
def s: java.lang.String = dyn(Foo()) as java.lang.String
```

```error
Type error: expected string, got Foo
```

## Error: Value members are read-only: x

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Pt = record (def x: int)
def pt = Pt(3)
pt.x = 4
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
warning[W0001]: def is redundant on a value class parameter: x
  --> <input>:2
   |
 2 | def Pt = record (def x: int)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0213]: Value members are read-only: x
  --> <input>:4:1
   |
 4 | pt.x = 4
   | ^^^^^^^^
```

## Error: Cannot assign final field: java.lang.Integer.MAX_VALUE

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
java.lang.Integer.MAX_VALUE = 1
```

```diagnostic
error[E0213]: Cannot assign final field: java.lang.Integer.MAX_VALUE
  --> <input>:2:1
   |
 2 | java.lang.Integer.MAX_VALUE = 1
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 25

```babble
def a = dyn(7)
def b = dyn(2)
def d = dyn(2.5)
assert(not (a == b))
assert(a == 7)
assert(a != b)
assert("x" + a == "x7")
assert(d == 2.5)
```

## Error: No applicable overload of java.lang.Boolean.logicalAnd for (any, bool)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
java.lang.Boolean.logicalAnd(dyn("bad"), true)
```

```diagnostic
error[E0221]: No applicable overload of java.lang.Boolean.logicalAnd for (any, bool)
  --> <input>:2:1
   |
 2 | java.lang.Boolean.logicalAnd(dyn("bad"), true)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: No applicable overload of java.lang.Integer.parseInt for (any)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
java.lang.Integer.parseInt(dyn(123))
```

```diagnostic
error[E0221]: No applicable overload of java.lang.Integer.parseInt for (any)
  --> <input>:2:1
   |
 2 | java.lang.Integer.parseInt(dyn(123))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 28

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.HashSet
def V = record (d: double, n: any?)
def uniq: mut java.util.Set of V = java.util.HashSet()
uniq.add(V(3.5, null))
uniq.add(V(2.0, null))
assert(uniq.contains(V(3.5, null)))
assert(uniq.contains(V(2, null)))
def sb1 = java.lang.StringBuilder("a")
def sb2 = java.lang.StringBuilder("a")
assert(same(sb1, sb1))
assert(not same(sb1, sb2))
assert(not same(sb1, null))
assert(same(null, null))
```

## Case 29

```babble
# skip interpreter-lean: unsupported: 'is'
def a: any = 3.5
def b: any = true
def n: any? = null
assert(a is double and b is bool and a is any and not (n is any))
```

```diagnostic
warning[W0004]: Redundant type test: double is always any
  --> <input>:5:38
   |
 5 | assert(a is double and b is bool and a is any and not (n is any))
   |                                      ^^^^^^^^ always true
```

## Case 30

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.ArrayList
def I = interface ( def id: fn (): int )
def C = class (def v: int) implements I, java.lang.Runnable (
    def id = fn (): int -> ( this.v )
    def run = fn () -> ( )
)
def c: any = C(9)
def jlTyped: java.util.List of any = java.util.ArrayList()
def jl: any = jlTyped
assert(c is I and c is C and c is java.lang.Runnable and jl is java.util.List)
```

```diagnostic
warning[W0004]: Redundant type test: C is always java.lang.Runnable
  --> <input>:10:30
   |
10 | assert(c is I and c is C and c is java.lang.Runnable and jl is java.util.List)
   |                              ^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Error: Cannot cast to a function type

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def fnAny: any = fn (x: int): int -> ( x + 1 )
def fnCast = fnAny as fn (x: int): int
```

```diagnostic
error[E0230]: Cannot cast to a function type
  --> <input>:3:23
   |
 3 | def fnCast = fnAny as fn (x: int): int
   |                       ^^^^^^^^^^^^^^^^
```

## Error: Type error: expected P, got P (expected T#, got T#)

```babble
# skip interpreter-lean: expects a front-end error
def make = fn (): any -> (
    def P = class (def x: int)
    P(1)
)
def P = class (def x: int)
def v: any = make()
def bad: P = v as P
```

```error
Type error: expected P, got P (expected T#, got T#)
```
