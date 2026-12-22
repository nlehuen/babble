# Member lookup, field assignment, interface conformance, and iterable resolution

References: `BIP008` (typing & object model), `BIP022` (intersections), `analysis.MemberTypes`.

```babble
# babble preamble
def tests = import("org.babblelang.tests")
def HasVal = interface ( def x: int )
def SubHasVal = interface extends HasVal ()
def Holder = class (var x: int, private def secret: int) implements SubHasVal ( def _s = fn (): int -> ( this.secret ) )
def GenBox of T = class (v0: T) ( var val = v0 )
def CntIter = class (private var i: int) (
    def hasNext = fn (): bool -> ( this.i < 2 )
    def next = fn mut (): int -> ( this.i += 1; this.i )
)
def JavaIterWrap = class (private def xs: list of int) (
    def iterator = fn (): java.util.Iterator of int -> ( this.xs.iterator() )
)
```

```skip
babblebabble: uses Java classes; expects a front-end error
interpreter-lean: expects a front-end error; unsupported: 'list'; unsupported: 'array'; stuck: No such name: import; unsupported: Java ...
```

## Array toString() and Object.getClass() resolve through MemberTypes

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def a = array.of(1, 2)
assert(a.toString() == "[1, 2]" and a.getClass().isArray())
```

## Unbounded type variable is not a scope

```babble
def f of T = fn (x: T) -> ( x.foo )
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:13:29
   |
13 | def f of T = fn (x: T) -> ( x.foo )
   |                             ^^^^^
```

## Reading private Babble member from outside fails

```babble
def h = Holder(1, 2)
h.secret
```

```diagnostic
error[E0211]: secret is private
  --> <input>:14:1
   |
14 | h.secret
   | ^^^^^^^^
```

## Unknown property on array keyword fails

```babble
array.foo
```

```diagnostic
error[E0232]: No such name in array: foo
  --> <input>:13:1
   |
13 | array.foo
   | ^^^^^^^^^
```

## Intersection of List and Collection resolves overloaded generic toArray

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def run = fn io (xs: mut shared (java.util.List of string & java.util.Collection of string)): int -> ( xs.toArray().size() )
assert(run(list("a", "b")) == 2)
```

## Intersection with Java interface public constant field resolves via getField

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def readMagic = fn (x: java.io.ObjectStreamConstants & java.lang.Runnable): short -> ( x.STREAM_MAGIC )
assert(not same(readMagic, null))
```

## Reading field inherited through sub-interface and bounded TypeVar

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def getSub = fn (s: SubHasVal): int -> ( s.x )
def getBound of (T: HasVal) = fn (t: T): int -> ( t.x )
def h = Holder(1, 9)
h.x = 20
assert(getSub(h) == 20 and getBound(h) == 20)
```

## Assigning field through sub-interface fails because interface members are def

```babble
def setSub = fn (s: mut SubHasVal, v: int) -> ( s.x = v )
```

```diagnostic
error[E0201]: Cannot assign to def member: x
  --> <input>:13:49
   |
13 | def setSub = fn (s: mut SubHasVal, v: int) -> ( s.x = v )
   |                                                 ^^^^^^^
```

## Assigning unannotated inferred field of generic class from outside checks substituted type

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def b = GenBox(1)
b.val = 5
assert(b.val == 5)
```

## Assigning mismatched type to unannotated generic class field fails

```babble
def b = GenBox(1)
b.val = "no"
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:14:9
   |
14 | b.val = "no"
   |         ^^^^
```

## Assigning missing member on class implementing interface fails

```babble
def h = Holder(1, 2)
h.nope = 3
```

```diagnostic
error[E0210]: No such member: nope
  --> <input>:14:1
   |
14 | h.nope = 3
   | ^^^^^^^^^^
```

## Assigning member on scalar reports Not a scope

```babble
def n = 1
n.foo = 2
```

```diagnostic
error[E0212]: Not a scope: n
  --> <input>:14:1
   |
14 | n.foo = 2
   | ^^^^^^^^^
```

## Overloaded method implementing two Java interfaces with same abstract signature deduplicates check

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def RunWrap = interface extends java.lang.Runnable ()
def Both = class (var n: int) implements RunWrap, tests.JavaClassDemo.SameSigRunnable (
    def run = overload ( fn mut (): void -> ( this.n += 1; () ), fn mut (k: int): void -> ( this.n += k; () ) )
)
def b = Both(0); b.run(); b.run(4)
assert(b.n == 5)
```

## Babble interface provides overloaded default method for Java interface

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def RunDef = interface extends java.lang.Runnable (
    def run = overload ( fn (): null -> ( null ), fn (k: int): null -> ( null ) )
)
def Impl = class () implements RunDef
def r: mut shared java.lang.Runnable = Impl(); r.run()
assert(not same(r, null))
```

## Inherited default method with wrong signature fails interface conformance

```babble
def Need = interface ( def m: fn (): int )
def BadDef = interface ( def m = fn (): string -> ( "no" ) )
def C = class () implements Need, BadDef
```

```diagnostic
error[E0201]: Type error: expected (): int, got (): string
  --> <input>:15:9
   |
15 | def C = class () implements Need, BadDef
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## For loop over bounded TypeVar and frozen TypeVar

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def sumT of (T: java.lang.Iterable of int) = fn (xs: T): int -> ( var s = 0; for x in xs do ( s += x ); s )
def sumF of (T: java.lang.Iterable of int) = fn (xs: shared T): int -> ( var s = 0; for x in xs do ( s += x ); s )
assert(sumT(list(1, 2, 3)) == 6 and sumF(freeze(list(4, 5))) == 9)
```

## For loop over intersection finds iterable second member mutable and frozen

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def sumI = fn (xs: java.io.Serializable & java.util.List of int): int -> ( var s = 0; for x in xs do ( s += x ); s )
def sumFI = fn (xs: shared (java.io.Serializable & java.util.List of int)): int -> ( var s = 0; for x in xs do ( s += x ); s )
assert(sumI(java.util.ArrayList(list(2, 3))) == 5 and sumFI(freeze(java.util.ArrayList(list(4, 5)))) == 9)
```

## For loop over non-iterable intersection reports error

```babble
def bad = fn (x: java.lang.Runnable & java.io.Serializable) -> ( for v in x do ( null ) )
```

```diagnostic
error[E0201]: Not iterable: java.lang.Runnable & java.io.Serializable
  --> <input>:13:75
   |
13 | def bad = fn (x: java.lang.Runnable & java.io.Serializable) -> ( for v in x do ( null ) )
   |                                                                           ^
```

## For loop over union of Java iterables and union of Java iterators

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def sumJI = fn (u: list of int | set of int): int -> ( var s = 0; for x in u do ( s += x ); s )
def sumIt = fn (u: mut java.util.Iterator of int | java.util.ListIterator of int): int -> ( var s = 0; for x in u do ( s += x ); s )
assert(sumJI(list(1, 2)) == 3 and sumIt(list(3, 4).iterator()) == 7)
```

## For loop over frozen union mixing list and array

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def sumMix = fn (u: shared (list of int | array of int)): int -> ( var s = 0; for x in u do ( s += x ); s )
assert(sumMix(freeze(array.of(5, 6))) == 11)
```

## For loop over Babble-to-Java iterator wrapper, direct Babble iterator, and Java Iterator

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var s1 = 0; for x in JavaIterWrap(list(10, 20)) do ( s1 += x )
var s2 = 0; for x in CntIter(0) do ( s2 += x )
def it = list(1, 2).iterator()
var c = 0; for _ in it do ( c += 1 )
assert(s1 == 30 and s2 == 3 and c == 2)
```

## For loop rejects Babble class with private iterator

```babble
def Priv = class () ( private def iterator = fn (): CntIter -> ( CntIter(0) ) )
for x in Priv() do ( null )
```

```diagnostic
error[E0201]: Not iterable: Priv
  --> <input>:14:10
   |
14 | for x in Priv() do ( null )
   |          ^^^^^^
```

## For loop rejects Babble class with non-bool hasNext

```babble
def BadNext = class () ( def hasNext = fn (): int -> ( 0 ); def next = fn (): int -> ( 1 ) )
for x in BadNext() do ( null )
```

```diagnostic
error[E0201]: Not iterable: BadNext
  --> <input>:14:10
   |
14 | for x in BadNext() do ( null )
   |          ^^^^^^^^^
```
