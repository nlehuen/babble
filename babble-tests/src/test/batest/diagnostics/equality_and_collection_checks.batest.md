# Equality, NaN, type-test, and collection lookup bug checks

References: `BIP066-I1`, `E0234` (`EqualsIncompatibleType`, `ImpossibleNullComparison`), `E0235` (`ModifyingCollectionWithItself`, `CollectionIncompatibleType`), `E0236` (`EqualsNaN`), `W0004` (`RedundantTypeTest`, `ImpossibleTypeTest`, `SizeGreaterThanOrEqualsZero`), `W0006` (`AmbiguousListRemove`), `W0007` (`DuplicateSetOrMapKey`), `ValueEqualityOverlap`, `EqualityAndTestChecks`, `CollectionLookupChecker`.

```babble
# babble preamble
def Shape = interface (def area: fn (): double)
def Circle = record (r: double) implements Shape (def area = fn (): double -> (this.r * this.r))
def Square = class (def s: double) implements Shape (def area = fn (): double -> (this.s * this.s))
def FinalTag = class (def k: int)
def Color = enum (def R; def G; def B)
```

## Disjoint scalar and nominal equality reports E0234

```babble
# skip interpreter-lean: expects a front-end error
assert(1 == "1")
```

```diagnostic
error[E0234]: Incompatible equality comparison: int and string can never be equal
  --> <input>:6:8
   |
 6 | assert(1 == "1")
   |        ^^^^^^^^ disjoint types 'int' and 'string'
```

## Disjoint concrete tuple arity reports E0234

```babble
# skip interpreter-lean: expects a front-end error
assert(tuple(1, 2) == tuple(1, 2, 3))
```

```diagnostic
error[E0234]: Incompatible equality comparison: tuple of (int, int) and tuple of (int, int, int) can never be equal
  --> <input>:6:8
   |
 6 | assert(tuple(1, 2) == tuple(1, 2, 3))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'tuple of (int, int)' and 'tuple of (int, int, int)'
```

## Disjoint concrete tuple element types report E0234

```babble
# skip interpreter-lean: expects a front-end error
assert(tuple(1, "a") == tuple(1, true))
```

```diagnostic
error[E0234]: Incompatible equality comparison: tuple of (int, string) and tuple of (int, bool) can never be equal
  --> <input>:6:8
   |
 6 | assert(tuple(1, "a") == tuple(1, true))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'tuple of (int, string)' and 'tuple of (int, bool)'
```

## Variadic spread tuples with disjoint prefix report E0234

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def cmpPack of (A..., B...) = fn (a: tuple of (int, A...), b: tuple of (bool, B...)): bool -> (a == b)
assert(not cmpPack(tuple(1, "x"), tuple(true, 2)))
```

```diagnostic
error[E0234]: Incompatible equality comparison: tuple of (int, borrowed A...) and tuple of (bool, borrowed B...) can never be equal
  --> <input>:6:96
   |
 6 | def cmpPack of (A..., B...) = fn (a: tuple of (int, A...), b: tuple of (bool, B...)): bool -> (a == b)
   |                                                                                                ^^^^^^ disjoint types 'tuple of (int, borrowed A...)' and 'tuple of (bool, borrowed B...)'
```

## Variadic spread tuples with overlapping prefix compile cleanly

```babble
# skip interpreter-lean: unsupported: 'tuple'
def cmpPack of (A...) = fn (a: tuple of (int, A...), b: tuple of (int, string)): bool -> (a == b)
assert(cmpPack(tuple(1, "x"), tuple(1, "x")) and not cmpPack(tuple(1, "x", "y"), tuple(1, "x")))
```

## Disjoint array element types report E0234

```babble
# skip interpreter-lean: expects a front-end error
assert(array.of(1, 2) == array.of("a", "b"))
```

```diagnostic
error[E0234]: Incompatible equality comparison: array of int and array of string can never be equal
  --> <input>:6:8
   |
 6 | assert(array.of(1, 2) == array.of("a", "b"))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'array of int' and 'array of string'
```

## Boxed Java List equality across distinct numeric scalars reports E0234

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
assert(list(1, 2) == list(1L, 2L))
```

```diagnostic
error[E0234]: Incompatible equality comparison: list of int and list of long can never be equal
  --> <input>:6:8
   |
 6 | assert(list(1, 2) == list(1L, 2L))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'list of int' and 'list of long'
```

## List versus Set equality reports E0234

```babble
# skip interpreter-lean: expects a front-end error
assert(list(1, 2) == set(1, 2))
```

```diagnostic
error[E0234]: Incompatible equality comparison: list of int and set of int can never be equal
  --> <input>:6:8
   |
 6 | assert(list(1, 2) == set(1, 2))
   |        ^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'list of int' and 'set of int'
```

## Set versus List equality reports E0234

```babble
# skip interpreter-lean: expects a front-end error
assert(set("a") == list("a"))
```

```diagnostic
error[E0234]: Incompatible equality comparison: set of string and list of string can never be equal
  --> <input>:6:8
   |
 6 | assert(set("a") == list("a"))
   |        ^^^^^^^^^^^^^^^^^^^^^ disjoint types 'set of string' and 'list of string'
```

## Disjoint Map key types report E0234

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
assert(map(entry("k", 1)) == map(entry(1, 1)))
```

```diagnostic
error[E0234]: Incompatible equality comparison: map of (string, int) and map of (int, int) can never be equal
  --> <input>:6:8
   |
 6 | assert(map(entry("k", 1)) == map(entry(1, 1)))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'map of (string, int)' and 'map of (int, int)'
```

## Disjoint Map value types report E0234

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
assert(map(entry("k", 1)) == map(entry("k", "v")))
```

```diagnostic
error[E0234]: Incompatible equality comparison: map of (string, int) and map of (string, string) can never be equal
  --> <input>:6:8
   |
 6 | assert(map(entry("k", 1)) == map(entry("k", "v")))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'map of (string, int)' and 'map of (string, string)'
```

## Disjoint Map.Entry value types report E0234

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def e1: java.util.Map.Entry of (string, int) = java.util.Map.entry("k", 1)
def e2: java.util.Map.Entry of (string, bool) = java.util.Map.entry("k", true)
assert(e1 == e2)
```

```diagnostic
error[E0234]: Incompatible equality comparison: entry of (string, int) and entry of (string, bool) can never be equal
  --> <input>:8:8
   |
 8 | assert(e1 == e2)
   |        ^^^^^^^^ disjoint types 'entry of (string, int)' and 'entry of (string, bool)'
```

## Disjoint Optional and Range container equality report E0234

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
assert((1..5) == ('a'..'e'))
```

```diagnostic
error[E0234]: Incompatible equality comparison: range of int(1..5) and range of char('a'..'e') can never be equal
  --> <input>:6:8
   |
 6 | assert((1..5) == ('a'..'e'))
   |        ^^^^^^^^^^^^^^^^^^^^ disjoint types 'range of int(1..5)' and 'range of char('a'..'e')'
```

## Impossible null comparison on left and right reports E0234

```babble
# skip interpreter-lean: expects a front-end error
def check = fn (x: int): bool -> (null == x)
assert(not check(1))
```

```diagnostic
error[E0234]: Impossible null comparison: non-nullable int cannot be null (always false for '==')
  --> <input>:6:35
   |
 6 | def check = fn (x: int): bool -> (null == x)
   |                                   ^^^^^^^^^ 'int' is non-nullable
```

## Nullable unions with disjoint payloads still overlap at null

```babble
# skip verifier-lean: Featherweight stuck on an operator on operands outside its types
def cmpNullable = fn (a: int?, b: string?): bool -> (a == b)
assert(cmpNullable(null, null) and not cmpNullable(1, "1") and not cmpNullable(1, null))
```

## Double.NaN equality reports E0236

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn (x: double): bool -> (x == java.lang.Double.NaN)
assert(not bad(1.0))
```

```diagnostic
error[E0236]: Comparison with NaN using '==' is always false: use isNaN(...) instead
  --> <input>:6:36
   |
 6 | def bad = fn (x: double): bool -> (x == java.lang.Double.NaN)
   |                                    ^^^^^^^^^^^^^^^^^^^^^^^^^ always evaluates to false under IEEE-754
   |
   = help: test for NaN with java.lang.Double.isNaN(x) or std/math.isNaN(x)
```

## Float.NaN inequality reports E0236

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn (x: float): bool -> (java.lang.Float.NaN != x)
assert(bad(1.0f))
```

```diagnostic
error[E0236]: Comparison with NaN using '!=' is always true: use isNaN(...) instead
  --> <input>:6:35
   |
 6 | def bad = fn (x: float): bool -> (java.lang.Float.NaN != x)
   |                                   ^^^^^^^^^^^^^^^^^^^^^^^^ always evaluates to true under IEEE-754
   |
   = help: test for NaN with java.lang.Double.isNaN(x) or std/math.isNaN(x)
```

## std/math.NAN equality reports E0236 while literally opts out

```babble
# skip interpreter-lean: expects a front-end error
def math = import("std/math")
def bad = fn (x: double): bool -> (x == math.NAN)
assert(not bad(0.0))
```

```diagnostic
error[E0236]: Comparison with NaN using '==' is always false: use isNaN(...) instead
  --> <input>:7:36
   |
 7 | def bad = fn (x: double): bool -> (x == math.NAN)
   |                                    ^^^^^^^^^^^^^ always evaluates to false under IEEE-754
   |
   = help: test for NaN with java.lang.Double.isNaN(x) or std/math.isNaN(x)
```

## literally (...) opts out of redundant and impossible is checks

```babble
# skip interpreter-lean: unsupported: 'is'
def check = fn (c: Circle, t: FinalTag): bool -> (
    literally (c is Shape) and not literally (t is Color)
)
assert(check(Circle(2.0), FinalTag(1)))
```

## Redundant and impossible is type tests emit W0004 while nullable is stays clean

```babble
# skip interpreter-lean: unsupported: 'is'
def check = fn (c: Circle, t: FinalTag, n: string?): bool -> (
    (c is Shape) and not (t is Color) and (n is int?)
)
assert(check(Circle(1.0), FinalTag(1), null))
```

```diagnostic
warning[W0004]: Redundant type test: Circle is always Shape
  --> <input>:7:6
   |
 7 |     (c is Shape) and not (t is Color) and (n is int?)
   |      ^^^^^^^^^^ always true

warning[W0004]: Impossible type test: FinalTag can never be Color
  --> <input>:7:27
   |
 7 |     (c is Shape) and not (t is Color) and (n is int?)
   |                           ^^^^^^^^^^ always false
```

## Collection contains with incompatible element type reports E0235

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def xs = list(1, 2, 3)
assert(not xs.contains("x"))
```

```diagnostic
error[E0235]: Incompatible element type for 'contains': container holds int, got string
  --> <input>:7:24
   |
 7 | assert(not xs.contains("x"))
   |                        ^^^ 'string' can never match 'int'
```

## Deque removeFirstOccurrence with incompatible element type reports E0235

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def dq = java.util.ArrayDeque of string()
dq.add("a")
assert(not dq.removeFirstOccurrence(42))
```

```diagnostic
error[E0235]: Incompatible element type for 'removeFirstOccurrence': container holds string, got int
  --> <input>:8:37
   |
 8 | assert(not dq.removeFirstOccurrence(42))
   |                                     ^^ 'int' can never match 'string'
```

## Collection removeAll with incompatible collection element type reports E0235

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def xs = list(1, 2, 3)
assert(not xs.removeAll(set("a", "b")))
```

```diagnostic
error[E0235]: Incompatible element type for 'removeAll': container holds int, got string
  --> <input>:7:25
   |
 7 | assert(not xs.removeAll(set("a", "b")))
   |                         ^^^^^^^^^^^^^ 'string' can never match 'int'
```

## Map get with incompatible key type reports E0235

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
assert(m.get(99) == null)
```

```diagnostic
error[E0235]: Incompatible key type for 'get': container holds string, got int
  --> <input>:7:14
   |
 7 | assert(m.get(99) == null)
   |              ^^ 'int' can never match 'string'
```

## Map containsValue with incompatible value type reports E0235

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
assert(not m.containsValue("one"))
```

```diagnostic
error[E0235]: Incompatible value type for 'containsValue': container holds int, got string
  --> <input>:7:28
   |
 7 | assert(not m.containsValue("one"))
   |                            ^^^^^ 'string' can never match 'int'
```

## Map two-arg remove(key, value) with incompatible value type reports E0235

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
assert(not m.remove("a", "one"))
```

```diagnostic
error[E0235]: Incompatible value type for 'remove': container holds int, got string
  --> <input>:7:26
   |
 7 | assert(not m.remove("a", "one"))
   |                          ^^^^^ 'string' can never match 'int'
```

## Modifying collection with itself in removeAll reports E0235

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def xs = list(1, 2)
discard(xs.removeAll(xs))
```

```diagnostic
error[E0235]: Modifying collection with itself in 'removeAll'
  --> <input>:7:9
   |
 7 | discard(xs.removeAll(xs))
   |         ^^^^^^^^^^^^^^^^ receiver and argument refer to the same collection
   |
   = help: use clear() to empty a collection

error[E0306]: Exclusivity error: mut target xs aliases argument xs
  --> <input>:7:22
   |
 7 | discard(xs.removeAll(xs))
   |                      ^^
```

## Modifying field collection with itself in retainAll reports E0235 while containsAll is clean

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Holder = class (def xs: mut shared list of int) (
    def ok = fn mut shared io (): bool -> (this.xs.containsAll(this.xs))
    def bad = fn mut shared io (): bool -> (this.xs.retainAll(this.xs))
)
assert(Holder(list(1)).ok())
```

```diagnostic
error[E0235]: Modifying collection with itself in 'retainAll'
  --> <input>:8:45
   |
 8 |     def bad = fn mut shared io (): bool -> (this.xs.retainAll(this.xs))
   |                                             ^^^^^^^^^^^^^^^^^^^^^^^^^^ receiver and argument refer to the same collection
   |
   = help: retainAll on itself has no effect; remove this call

error[E0306]: Exclusivity error: mut target this.xs aliases argument this.xs
  --> <input>:8:63
   |
 8 |     def bad = fn mut shared io (): bool -> (this.xs.retainAll(this.xs))
   |                                                               ^^^^^^^
```

## Ambiguous list.remove on list of int warns W0006 while explicit index opt-outs stay clean

```babble
# skip interpreter-lean: unsupported: 'list'
def xs = list(10, 20, 30, 40)
discard(xs.remove(0))
discard(xs.remove(int(0)))
discard(xs.remove(xs.size() - 1))
discard(literally (xs.remove(0)))
assert(xs == list of int())
```

```diagnostic
warning[W0006]: Ambiguous list.remove call on list of int (resolves to index removal)
  --> <input>:7:9
   |
 7 | discard(xs.remove(0))
   |         ^^^^^^^^^^^^ ambiguous index vs. element removal
   |
   = help: use remove(int(idx)) (or removeFirst()/removeLast() on JVM) for index removal, or remove(java.lang.Integer.valueOf(v)) for element removal
```

## Duplicate set and map literal keys emit W0007 across scalar, negative, and enum constants

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: char literal
def s1 = set(1, -2, -2)
def s2 = sortedset(-5L, -5L)
def s3 = set(true, true)
def s4 = set('a', 'a')
def s5 = set(null, null)
def s6 = set(Color.R, Color.R)
def m1 = map(entry("k", 1), entry(value: 2, key: "k"))
assert(s1.size() + s2.size() + s3.size() + s4.size() + s5.size() + s6.size() + m1.size() == 8)
```

```diagnostic
warning[W0007]: Duplicate set element in set(...): -2
  --> <input>:6:21
   |
 6 | def s1 = set(1, -2, -2)
   |                 -- first occurrence here
   |                     ^^ duplicate element

warning[W0007]: Duplicate set element in sortedset(...): -5L
  --> <input>:7:25
   |
 7 | def s2 = sortedset(-5L, -5L)
   |                    --- first occurrence here
   |                         ^^^ duplicate element

warning[W0007]: Duplicate set element in set(...): true
  --> <input>:8:20
   |
 8 | def s3 = set(true, true)
   |              ---- first occurrence here
   |                    ^^^^ duplicate element

warning[W0007]: Duplicate set element in set(...): 'a'
  --> <input>:9:19
   |
 9 | def s4 = set('a', 'a')
   |              --- first occurrence here
   |                   ^^^ duplicate element

warning[W0007]: Duplicate set element in set(...): null
  --> <input>:10:20
   |
10 | def s5 = set(null, null)
   |              ---- first occurrence here
   |                    ^^^^ duplicate element

warning[W0007]: Duplicate set element in set(...): Color.R
  --> <input>:11:23
   |
11 | def s6 = set(Color.R, Color.R)
   |              ------- first occurrence here
   |                       ^^^^^^^ duplicate element

warning[W0007]: Duplicate map key in map(...): "k"
  --> <input>:12:50
   |
12 | def m1 = map(entry("k", 1), entry(value: 2, key: "k"))
   |                    --- first occurrence here
   |                                                  ^^^ duplicate key
```

## Redundant and impossible container/string/array/tuple/CharSequence size comparisons emit W0004

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
def check = fn (xs: list of int, m: map of (string, int), s: string, a: array of int, cs: java.lang.CharSequence, t: tuple of (int, int)): bool -> (
    (xs.size() >= 0) and (0 <= m.size()) and (list(1).size() >= 0) and not (s.length() < 0) and not (0 > a.size()) and (cs.length() >= 0) and (t.size() >= 0)
)
assert(check(list(1), map(entry("a", 1)), "hi", array.of(1), "cs", tuple(1, 2)))
```

```diagnostic
warning[W0004]: Redundant size comparison: list(1).size() is always >= 0
  --> <input>:7:47
   |
 7 |     (xs.size() >= 0) and (0 <= m.size()) and (list(1).size() >= 0) and not (s.length() < 0) and not (0 > a.size()) and (cs.length() >= 0) and (t.size() >= 0)
   |                                               ^^^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Impossible size comparison: s.length() is never < 0
  --> <input>:7:77
   |
 7 |     (xs.size() >= 0) and (0 <= m.size()) and (list(1).size() >= 0) and not (s.length() < 0) and not (0 > a.size()) and (cs.length() >= 0) and (t.size() >= 0)
   |                                                                             ^^^^^^^^^^^^^^ always false

warning[W0004]: Impossible size comparison: a.size() is never < 0
  --> <input>:7:102
   |
 7 |     (xs.size() >= 0) and (0 <= m.size()) and (list(1).size() >= 0) and not (s.length() < 0) and not (0 > a.size()) and (cs.length() >= 0) and (t.size() >= 0)
   |                                                                                                      ^^^^^^^^^^^^ always false

warning[W0004]: Redundant size comparison: cs.length() is always >= 0
  --> <input>:7:121
   |
 7 |     (xs.size() >= 0) and (0 <= m.size()) and (list(1).size() >= 0) and not (s.length() < 0) and not (0 > a.size()) and (cs.length() >= 0) and (t.size() >= 0)
   |                                                                                                                         ^^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant size comparison: t.size() is always >= 0
  --> <input>:7:144
   |
 7 |     (xs.size() >= 0) and (0 <= m.size()) and (list(1).size() >= 0) and not (s.length() < 0) and not (0 > a.size()) and (cs.length() >= 0) and (t.size() >= 0)
   |                                                                                                                                                ^^^^^^^^^^^^^ always true
```

## Explicit parenthesized receiver and RHS size offset on List of int stay clean

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'int'
# skip wasm: not portable: java.util.ArrayList
def jl: mut java.util.List of int = java.util.ArrayList()
discard(jl.add(10))
discard(jl.add(20))
discard(((jl)).remove((int(0))))
discard(jl.remove(-1 + jl.size()))
assert(jl.isEmpty())
```

## Incompatible map value lookups and disjoint map or entry equality report E0235 and E0234

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
def b1 = m.containsValue("bad")
def b2 = m.remove("a", "bad")
def b3 = map(entry("a", 1)) == map(entry("a", "x"))
def b4 = (entry("a", 1) == entry("a", "x")) or (entry("a", 1) == entry(1, 1))
assert(b1 or b2 or b3 or b4)
```

```diagnostic
error[E0235]: Incompatible value type for 'containsValue': container holds int, got string
  --> <input>:7:26
   |
 7 | def b1 = m.containsValue("bad")
   |                          ^^^^^ 'string' can never match 'int'

error[E0235]: Incompatible value type for 'remove': container holds int, got string
  --> <input>:8:24
   |
 8 | def b2 = m.remove("a", "bad")
   |                        ^^^^^ 'string' can never match 'int'

error[E0234]: Incompatible equality comparison: map of (string, int) and map of (string, string) can never be equal
  --> <input>:9:10
   |
 9 | def b3 = map(entry("a", 1)) == map(entry("a", "x"))
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'map of (string, int)' and 'map of (string, string)'

error[E0234]: Incompatible equality comparison: entry of (string, int) and entry of (string, string) can never be equal
  --> <input>:10:11
   |
10 | def b4 = (entry("a", 1) == entry("a", "x")) or (entry("a", 1) == entry(1, 1))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'entry of (string, int)' and 'entry of (string, string)'

error[E0234]: Incompatible equality comparison: entry of (string, int) and entry of (int, int) can never be equal
  --> <input>:10:49
   |
10 | def b4 = (entry("a", 1) == entry("a", "x")) or (entry("a", 1) == entry(1, 1))
   |                                                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'entry of (string, int)' and 'entry of (int, int)'
```

## Disjoint list-vs-set, array, and tuple equality reports E0234

```babble
# skip interpreter-lean: expects a front-end error
def b1 = (set(1) == list(1)) or (list(1) == set(1))
def b2 = (array of int).of(1) == (array of string).of("a")
def b3 = tuple(1, "a") == tuple(1, 2)
assert(b1 or b2 or b3)
```

```diagnostic
error[E0234]: Incompatible equality comparison: set of int and list of int can never be equal
  --> <input>:6:11
   |
 6 | def b1 = (set(1) == list(1)) or (list(1) == set(1))
   |           ^^^^^^^^^^^^^^^^^ disjoint types 'set of int' and 'list of int'

error[E0234]: Incompatible equality comparison: list of int and set of int can never be equal
  --> <input>:6:34
   |
 6 | def b1 = (set(1) == list(1)) or (list(1) == set(1))
   |                                  ^^^^^^^^^^^^^^^^^ disjoint types 'list of int' and 'set of int'

error[E0234]: Incompatible equality comparison: array of int and array of string can never be equal
  --> <input>:7:10
   |
 7 | def b2 = (array of int).of(1) == (array of string).of("a")
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'array of int' and 'array of string'

error[E0234]: Incompatible equality comparison: tuple of (int, string) and tuple of (int, int) can never be equal
  --> <input>:8:10
   |
 8 | def b3 = tuple(1, "a") == tuple(1, 2)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'tuple of (int, string)' and 'tuple of (int, int)'
```

## Duplicate set elements with spread warn W0007 while helper entries in map stay clean

```babble
# skip interpreter-lean: unsupported: 'entry'
def mkEntry = fn (): shared entry of (string, int) -> (entry("x", 1))
def m = map(mkEntry(), entry("k", 3), entry("k", 4))
def s = set(...tuple(9), 7, 7)
assert(m.size() + s.size() == 4)
```

```diagnostic
warning[W0007]: Duplicate map key in map(...): "k"
  --> <input>:7:45
   |
 7 | def m = map(mkEntry(), entry("k", 3), entry("k", 4))
   |                              --- first occurrence here
   |                                             ^^^ duplicate key

warning[W0007]: Duplicate set element in set(...): 7
  --> <input>:8:29
   |
 8 | def s = set(...tuple(9), 7, 7)
   |                          - first occurrence here
   |                             ^ duplicate element
```
