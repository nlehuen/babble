# Core generics: parameterized functions, classes, records, interfaces, standalone `of`, covariance, and errors

References: BIP008 (generics), BIP012 (`of` type application and class body newlines)
Note: type inference, widening hints, Java bounds, and polymorphic values are in types/generics_and_inference.batest

```babble
# babble preamble
def id of T = fn (x: T): T -> ( x )

def Box of T = class (def value: T) (
    def mapBox of U = fn (func: fn (x: T): shared U): Box of U -> ( Box(func(this.value)) )
)

def ValBox of T = record (value: T)
```

## Case 1

```babble
def bi: Box of int = Box(5)
def bd: Box of double = bi.mapBox(fn (x) -> ( x * 1.5 ))
def s: string = id("hello")
assert(bi.value == 5)
assert(bd.value == 7.5)
assert(s == "hello")
```

## Records are immutable, so ValBox of T is covariant; raw `is ValBox` narrows a nullable generic

```babble
# skip interpreter-lean: unsupported: 'is'
def bi: ValBox of int = ValBox(9)
def bu: ValBox of (int | double) = bi
def ba: ValBox of any = bi
def mb: ValBox? of int = bi
def n = if mb is ValBox then ( mb.value ) else ( 0 )
assert(bu.value == 9)
assert(ba.value == 9)
assert(n == 9)
```

## Case 3

```babble
def Getter of T = interface (
    def get: fn (): T
)
def Holder of T = class (def v: T) implements Getter of T (
    def get = fn (): T -> ( this.v )
)
def g: Getter of string = Holder("babble")
assert(g.get() == "babble")
```

## Mutable generic classes are invariant: Box of int is not Box of double

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bi: Box of int = Box(1)
def bd: Box of double = bi
```

```diagnostic
error[E0201]: Type error: expected Box(double), got Box(int)
  --> <input>:9:25
   |
 9 | def bd: Box of double = bi
   |         ------------- expected type declared here
   |                         ^^
```

## Erased generics cannot be checked at runtime via `as`

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def anyVal: any = Box(1)
def bad = anyVal as Box of int
```

```diagnostic
error[E0230]: Cannot cast to parameterized type: Box of int
  --> <input>:9:21
   |
 9 | def bad = anyVal as Box of int
   |                     ^^^^^^^^^^
```

## Error: Cannot cast to type parameter: T

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad of T = fn (x: any) -> ( x as T )
```

```diagnostic
error[E0230]: Cannot cast to type parameter: T
  --> <input>:8:38
   |
 8 | def bad of T = fn (x: any) -> ( x as T )
   |                                      ^
```

## Error: Missing type arguments: Box

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def b: Box = Box(1)
```

```diagnostic
error[E0202]: Missing type arguments: Box
  --> <input>:8:8
   |
 8 | def b: Box = Box(1)
   |        ^^^
```

## First-class standalone type application (BIP012-D4)

```babble
# skip interpreter-lean: unsupported: 'list'
def idInt = id of int
def IntBox = ValBox of int
def IntList = list of int
assert(idInt(42) == 42)
assert(IntBox(7).value == 7)
assert(IntList(1, 2, 3).size() == 3)
```

## `?` binds tighter than `of`: `list of int?` is a non-null list of nullable ints

```babble
# skip interpreter-lean: unsupported: 'list'
def xs: list of int? = list of int? (1, null, 3)
def ys: list? of int = null
assert(xs.size() == 3)
assert(ys == null)
```

## Newline before class body (BIP012-D5), curried calls, and `.of` as a member name

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def Cell = class (def x: int) (
    def get = fn () -> ( this.x )
)
def add = fn (a: int) -> ( fn (b: int) -> ( a + b ) )
assert(Cell(5).get() == 5)
assert(add(2)(3) == 5)
assert(java.util.List.of(10).size() == 1)
```

## Error: Cannot apply type arguments to an overload set: ov

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def ov = overload (fn (x: int): int -> (x), fn (s: string): int -> (s.length()))
def bad = ov of int
```

```diagnostic
error[E0208]: Cannot apply type arguments to an overload set: ov
  --> <input>:9:17
   |
 9 | def bad = ov of int
   |                 ^^^
```

## Error: (listofint) is not generic

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = (list of int) of string
```

```diagnostic
error[E0230]: (listofint) is not generic
  --> <input>:8:28
   |
 8 | def bad = (list of int) of string
   |                            ^^^^^^
```

## Error: Wrong number of type arguments: expected 1, got 2

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = list of (int, string)
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:8:19
   |
 8 | def bad = list of (int, string)
   |                   ^^^^^^^^^^^^^
```

## Error: plain is not generic

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def plain = fn (x: int): int -> (x)
def bad = plain of int
```

```diagnostic
error[E0230]: plain is not generic
  --> <input>:9:20
   |
 9 | def bad = plain of int
   |                    ^^^
```

## Error: Wrong number of type arguments: expected 1, got 2 (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = id of (int, string)
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:8:17
   |
 8 | def bad = id of (int, string)
   |                 ^^^^^^^^^^^^^
```

## Error: Type error: type argument int cannot be a primitive in array of T

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def firstOf of T = fn (xs: array of T): T -> (xs.get(0))
def bad = firstOf of int
```

```diagnostic
error[E0306]: Type error: type argument int cannot be a primitive in array of borrowed T
  --> <input>:9:22
   |
 9 | def bad = firstOf of int
   |                      ^^^
```

## Error: (Boxofint) is not generic

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = (Box of int) of string
```

```diagnostic
error[E0230]: (Boxofint) is not generic
  --> <input>:8:27
   |
 8 | def bad = (Box of int) of string
   |                           ^^^^^^
```

## Error: Wrong number of type arguments: expected 1, got 2 (3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = Box of (int, string)
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:8:18
   |
 8 | def bad = Box of (int, string)
   |                  ^^^^^^^^^^^^^
```

## Error: Type error: type argument int cannot be a primitive in array of T (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def ArrBox of T = class (def xs: array of T)
def bad = ArrBox of int
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of T
  --> <input>:9:21
   |
 9 | def bad = ArrBox of int
   |                     ^^^
```

## Error: (java.util.ArrayListofint) is not generic

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = (java.util.ArrayList of int) of string
```

```diagnostic
error[E0230]: (java.util.ArrayListofint) is not generic
  --> <input>:8:43
   |
 8 | def bad = (java.util.ArrayList of int) of string
   |                                           ^^^^^^
```

## Generic record swap and expected-type int to double widening

```babble
# skip verifier-lean: outside the fragment: record equality on a field of unknown type
def Pair of (A, B) = record (a: A, b: B) (
    def swap = fn (): Pair of (B, A) -> ( Pair(this.b, this.a) )
)
def p1 = Pair(1, "two")
assert(p1 == Pair(1, "two"))
assert(p1.swap() == Pair("two", 1))
def pd: Pair of (double, double) = Pair(1, 2)
assert(pd == Pair(1.0, 2.0))
```

## Generic method on a non-generic class

```babble
# skip verifier-lean: outside the fragment: record equality on a field of unknown type
def Pair of (A, B) = record (a: A, b: B)
def Mapper = class () (
    def mapPair of (A, B) = fn (p: shared Pair of (A, B), f: fn (a: A): shared B): Pair of (B, B) -> ( Pair(f(p.a), p.b) )
)
assert(Mapper().mapPair(Pair(4, "4"), fn (n) -> ( "" + n )) == Pair("4", "4"))
```

## Static block on a generic class and contextual nullable default

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Tagged of T = class (def value: T) static (
    def label = "tagged"
)
assert(Tagged.label == "tagged")
assert(Tagged(true).value == true)

def optOrNull of T = fn (x: T? = null): T? -> ( x )
def emptyOpt: int? = optOrNull()
assert(emptyOpt == null)
assert(optOrNull(3) == 3)
```
