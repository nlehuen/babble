# Generic bounds, Java wildcards, accessibleType, generic unification, and type-argument validation

References: BIP008 (generics), BIP011 (core types & variance), BIP021 (generic callables)
Target classes: TypeChecker (satisfiesJavaBound, accessibleType, unify, unifyReturnSingle,
canWidenTypeVarToDouble, genericBabbleCall)

```babble
# babble preamble
def Box of T = class (def v: T)
def wrap of T = fn (x: shared T): Box of T -> ( Box(x) )
def unwrap of T = fn (b: Box of T): T -> ( b.v )
def id of T = fn (x: T): T -> ( x )
def apply of (A, B) = fn (x: A, f: fn (a: A): B): B -> ( f(x) )
```

## Case 1

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.ArrayList
def xs: mut shared java.util.ArrayList of string = java.util.ArrayList()
xs.add("c"); xs.add("a"); xs.add("b")
assert(java.util.Collections.max(xs) == "c")
assert(java.util.List.copyOf(xs).size() == 3)
```

## Case 2

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.ArrayList
def xs: mut shared java.util.ArrayList of string = java.util.ArrayList()
xs.add("bbb"); xs.add("a"); xs.add("cc")
def cmp = fn io (a: mut shared java.lang.CharSequence, b: mut shared java.lang.CharSequence): int -> (
    java.lang.StringBuilder(a).length() - java.lang.StringBuilder(b).length()
)
java.util.Collections.sort(xs, cmp)
assert(xs.get(0) == "a" and xs.get(2) == "bbb")
```

## Error: Type error: type argument Bad does not satisfy bound T of java.util....

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def Bad = class ()
def xs: java.util.List of Bad = java.util.List.of(Bad())
java.util.Collections.max(xs)
```

```diagnostic
error[E0205]: Type error: type argument Bad does not satisfy bound T of java.util.Collections.max
  --> <input>:8:1
   |
 8 | java.util.Collections.max(xs)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: type argument java.awt.Point does not satisfy bound T of...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def ptList: java.util.List of java.awt.Point = java.util.Collections.singletonList(java.awt.Point(1, 2))
java.util.Collections.max(ptList)
```

```diagnostic
error[E0205]: Type error: type argument java.awt.Point does not satisfy bound T of java.util.Collections.max
  --> <input>:7:1
   |
 7 | java.util.Collections.max(ptList)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 5

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.ArrayList
def intList: mut shared java.util.ArrayList of java.lang.Integer = java.util.ArrayList()
intList.add(3)
intList.add(7)
def it: java.util.Iterator of int = java.util.Collections.emptyIterator()
def lst: java.util.List of int = java.util.List.of(1, 2)
assert(java.util.Collections.max(intList) == 7 and not it.hasNext() and lst.size() == 2)
```

## Case 6

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.EnumMap
def em: java.util.EnumMap of (java.nio.file.AccessMode, int) = java.util.EnumMap(java.util.Collections.singletonMap(java.nio.file.AccessMode.READ, 5))
assert(em.get(java.nio.file.AccessMode.READ) == 5)
```

## Case 7

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.EnumSet.of
def modes: java.util.EnumSet of java.nio.file.AccessMode = java.util.EnumSet.of(java.nio.file.AccessMode.READ)
assert(modes.size() == 1)
```

## Error: Type error: type argument any does not satisfy bound E of java.util....

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badObjEnum: java.util.EnumSet? of java.lang.Object = null
```

```diagnostic
error[E0205]: Type error: type argument any does not satisfy bound E of java.util.EnumSet
  --> <input>:6:39
   |
 6 | def badObjEnum: java.util.EnumSet? of java.lang.Object = null
   |                                       ^^^^^^^^^^^^^^^^
```

## Error: Type error: type argument string does not satisfy bound E of java.ut...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badEnum: java.util.EnumSet? of java.lang.String = null
```

```diagnostic
error[E0205]: Type error: type argument string does not satisfy bound E of java.util.EnumSet
  --> <input>:6:36
   |
 6 | def badEnum: java.util.EnumSet? of java.lang.String = null
   |                                    ^^^^^^^^^^^^^^^^
```

## Case 10

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Collections.emptyIterator
def sub = java.util.List.of(10, 20, 30).subList(1, 3)
def emptyIt: java.util.Iterator of string = java.util.Collections.emptyIterator()
def setView = java.util.Collections.singleton("hi")
assert(sub.get(0) == 20 and not emptyIt.hasNext() and setView.contains("hi"))
```

## Case 11

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.regex.Pattern.split
def parts = java.util.regex.Pattern.compile(",").split("a,b,c")
def takeArr = fn (arr: list of string): int -> ( arr.size() )
def asList = java.util.Arrays.asList(parts)
assert(takeArr(asList) == 3 and parts.size() == 3)
```

## Case 12

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'is'
# skip wasm: not portable: java.util.ArrayList
def listCtor = java.util.ArrayList(java.util.List.of(4, 5))
def mapCtor = java.util.HashMap(java.util.Map.of("k", 9))
def rev: java.util.Comparator of int = java.util.Collections.reverseOrder()
def cDyn: java.lang.CharSequence = java.lang.StringBuilder("hi")
assert(listCtor.size() == 2 and mapCtor.get("k") == 9)
assert(cDyn is java.lang.Appendable and not (rev is java.lang.Comparable))
```

## Error: Type error: expected list(string), got java.util.ArrayList(int)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badList: java.util.List of string = java.util.ArrayList(java.util.List.of(1, 2))
```

```diagnostic
error[E0201]: Type error: expected list(string), got java.util.ArrayList(int)
  --> <input>:6:41
   |
 6 | def badList: java.util.List of string = java.util.ArrayList(java.util.List.of(1, 2))
   |              ------------------------ expected type declared here
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 14

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.stream.Stream.toList
def toAny of T = fn (x: T): any? -> (
    def _: any? = x
    def z: T | int = x
    z
)
def mapped = java.util.List.of(1, 2, 3).stream().map(fn (x) -> ( x * 10 )).toList()
assert(toAny(7) == 7 and mapped.toString() == "[10, 20, 30]")
```

## Case 15

```babble
def b1: Box of int = wrap(7)
def b2: Box of Box of int = wrap(wrap(9))
assert(b1.v == 7 and unwrap(b2).v == 9)
```

## Case 16

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.function.Function
def fSam: mut shared java.util.function.Function of (int, int) = id
def opt: java.util.Optional of int = java.util.Optional.of(5)
def emptyL: java.util.List of string = java.util.Collections.emptyList()
assert(java.util.Optional.of(4).map(fSam).get() == 4)
assert(opt.orElse(0) == 5 and emptyL.size() == 0)
```

## Case 17

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def wrapOpt of T = fn (x: T?): T? -> ( x )
def firstElem of T = fn (xs: java.util.List of T): T? -> ( if xs.isEmpty() then ( null ) else ( xs.get(0) ) )
def bd: Box of double = wrap(1)
assert(bd.v == 1.0 and apply(4, fn (n) -> ( n * 2 + 1 )) == 9)
assert(wrapOpt(1) == 1 and firstElem(java.util.List.of("k")) == "k")
```

## Case 18

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Collections.singletonList
def first of T = fn (xs: java.util.List of T): T? -> ( xs.get(0) )
def orDefault of T = fn (x: T?, d: T): any? -> ( if x != null then ( x ) else ( d ) )
def xs = java.util.Collections.singletonList("hi")
assert(first(xs) == "hi" and orDefault(null, 9) == 9 and orDefault(4, 9) == 4)
```

## Case 19

```babble
def u: int | string = 7
assert(unwrap(Box(3)) == 3 and id(u) == 7 and apply(5, fn (n: int): int -> ( n + 1 )) == 6)
```

## Case 20

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Optional.map
def runSam of T = fn io (f: mut shared java.util.function.Function of (T, int), x: shared T): int? -> ( f.apply(x) )
def opt = java.util.Optional.of(5).map(fn (x: int) -> ( x + 1 ))
assert(apply(10, fn (n) -> ( n + 1 )) == 11)
assert(runSam(fn (s: string): int -> ( java.lang.String(s).length() ), "hello") == 5)
assert(opt.orElse(0) == 6)
```

## Case 21

```babble
def wrapGen of T = fn (func: fn (): T): T -> ( func() )
def dWid: double = wrapGen(fn () -> ( 1 ))
assert(dWid == 1.0)
```

## Case 22

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Objects.requireNonNullElse
def r = java.util.Objects.requireNonNullElse(1, 2.5)
assert(r == 1.0)
```

## Error: Missing type: cannot infer type arguments for uninf

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def uninf of T = fn (): T? -> ( null )
uninf()
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for uninf
  --> <input>:7:1
   |
 7 | uninf()
   | ^^^^^^^
```

## Error: Wrong number of type arguments: expected 1, got 2

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def b: Box? of (int, string) = null
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:6:8
   |
 6 | def b: Box? of (int, string) = null
   |        ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Wrong number of type arguments: expected 1, got 2 (2)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badJava: java.util.ArrayList? of (int, string) = null
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:6:14
   |
 6 | def badJava: java.util.ArrayList? of (int, string) = null
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Wrong number of type arguments: expected 0, got 1

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Plain = class ()
def x: Plain of int = Plain()
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 0, got 1
  --> <input>:7:8
   |
 7 | def x: Plain of int = Plain()
   |        ^^^^^^^^^^^^
```

## Error: Wrong number of type arguments: expected 0, got 1 (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad: int of int = 1
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 0, got 1
  --> <input>:6:10
   |
 6 | def bad: int of int = 1
   |          ^^^^^^^^^^
```

## A record stays covariant through members that never mention its type parameter

The variance analysis reads every member, here an inferred `def` and an overload set, while the record's members are being typed.

```babble
# skip interpreter-lean: unsupported: 'overload'
def Tagged of T = record (v: T) (
    def k = 3
    def o = overload (fn (x: int): int -> ( x ), fn (s: string): string -> ( s ))
)
def b: Tagged of any = Tagged(1)
assert(b.k == 3 and b.o(2) == 2 and b.o("s") == "s")
```
