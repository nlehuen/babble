# Equality, NaN, type-test, and collection lookup bug checks

References: `BIP066-I1`, `E0234` (`EqualsIncompatibleType`, `ImpossibleNullComparison`), `E0235` (`ModifyingCollectionWithItself`, `CollectionIncompatibleType`), `E0236` (`EqualsNaN`), `W0004` (`RedundantTypeTest`, `ImpossibleTypeTest`, `SizeGreaterThanOrEqualsZero`), `W0006` (`AmbiguousListRemove`), `W0007` (`DuplicateSetOrMapKey`), `ValueEqualityOverlap`, `EqualityAndTestChecks`, `CollectionLookupChecker`.

```babble
;; babble preamble
def Shape = interface (def area: fn (): double)
def Circle = record (r: double) implements Shape (def area = fn (): double -> (this.r * this.r))
def Square = class (def s: double) implements Shape (def area = fn (): double -> (this.s * this.s))
def FinalTag = class (def k: int) ()
def Color = enum (def R; def G; def B)
```

## Disjoint scalar and nominal equality reports E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(1 == "1")
```

```error
Incompatible equality comparison: int and string can never be equal
```

## Disjoint concrete tuple arity reports E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(tuple(1, 2) == tuple(1, 2, 3))
```

```error
Incompatible equality comparison: tuple of (int, int) and tuple of (int, int, int) can never be equal
```

## Disjoint concrete tuple element types report E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(tuple(1, "a") == tuple(1, true))
```

```error
Incompatible equality comparison: tuple of (int, string) and tuple of (int, bool) can never be equal
```

## Variadic spread tuples with disjoint prefix report E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def cmpPack = fn of (A..., B...) (a: tuple of (int, A...), b: tuple of (bool, B...)): bool -> (a == b)
assert(not cmpPack(tuple(1, "x"), tuple(true, 2)))
```

```error
Incompatible equality comparison: tuple of (int, borrowed A...) and tuple of (bool, borrowed B...) can never be equal
```

## Variadic spread tuples with overlapping prefix compile cleanly

```babble
;; skip interpreter-lean: unsupported: 'tuple'
def cmpPack = fn of (A...) (a: tuple of (int, A...), b: tuple of (int, string)): bool -> (a == b)
assert(cmpPack(tuple(1, "x"), tuple(1, "x")) and not cmpPack(tuple(1, "x", "y"), tuple(1, "x")))
```

## Disjoint array element types report E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(array.of(1, 2) == array.of("a", "b"))
```

```error
Incompatible equality comparison: array of int and array of string can never be equal
```

## Boxed Java List equality across distinct numeric scalars reports E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(list(1, 2) == list(1L, 2L))
```

```error
Incompatible equality comparison: list of int and list of long can never be equal
```

## List versus Set equality reports E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(list(1, 2) == set(1, 2))
```

```error
Incompatible equality comparison: list of int and set of int can never be equal
```

## Set versus List equality reports E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(set("a") == list("a"))
```

```error
Incompatible equality comparison: set of string and list of string can never be equal
```

## Disjoint Map key types report E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(map(entry("k", 1)) == map(entry(1, 1)))
```

```error
Incompatible equality comparison: map of (string, int) and map of (int, int) can never be equal
```

## Disjoint Map value types report E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert(map(entry("k", 1)) == map(entry("k", "v")))
```

```error
Incompatible equality comparison: map of (string, int) and map of (string, string) can never be equal
```

## Disjoint Map.Entry value types report E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def e1: java.util.Map.Entry of (string, int) = java.util.Map.entry("k", 1)
def e2: java.util.Map.Entry of (string, bool) = java.util.Map.entry("k", true)
assert(e1 == e2)
```

```error
Incompatible equality comparison: entry of (string, int) and entry of (string, bool) can never be equal
```

## Disjoint Optional and Range container equality report E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
assert((1..5) == ('a'..'e'))
```

```error
Incompatible equality comparison: range of int(1..5) and range of char('a'..'e') can never be equal
```

## Impossible null comparison on left and right reports E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def check = fn (x: int): bool -> (null == x)
assert(not check(1))
```

```error
Impossible null comparison: non-nullable int cannot be null (always false for '==')
```

## Nullable unions with disjoint payloads still overlap at null

```babble
;; skip verifier-lean: Featherweight stuck on an operator on operands outside its types
def cmpNullable = fn (a: int?, b: string?): bool -> (a == b)
assert(cmpNullable(null, null) and not cmpNullable(1, "1") and not cmpNullable(1, null))
```

## Double.NaN equality reports E0236

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: double): bool -> (x == java.lang.Double.NaN)
assert(not bad(1.0))
```

```error
Comparison with NaN using '==' is always false: use isNaN(...) instead
```

## Float.NaN inequality reports E0236

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: float): bool -> (java.lang.Float.NaN != x)
assert(bad(1.0f))
```

```error
Comparison with NaN using '!=' is always true: use isNaN(...) instead
```

## std/math.NAN equality reports E0236 while literally opts out

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def math = import("std/math")
def bad = fn (x: double): bool -> (x == math.NAN)
assert(not bad(0.0))
```

```error
Comparison with NaN using '==' is always false: use isNaN(...) instead
```

## literally (...) opts out of redundant and impossible is checks

```babble
;; skip interpreter-lean: unsupported: 'is'
def check = fn (c: Circle, t: FinalTag): bool -> (
    literally (c is Shape) and not literally (t is Color)
)
assert(check(Circle(2.0), FinalTag(1)))
```

## Redundant and impossible is type tests emit W0004 while nullable is stays clean

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'is'
def check = fn (c: Circle, t: FinalTag, n: string?): bool -> (
    (c is Shape) and not (t is Color) and (n is int?)
)
assert(check(Circle(1.0), FinalTag(1), null))
```

```stderr
Warning: Redundant type test: Circle is always Shape
Warning: Impossible type test: FinalTag can never be Color
```

## Collection contains with incompatible element type reports E0235

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def xs = list(1, 2, 3)
assert(not xs.contains("x"))
```

```error
Incompatible element type for 'contains': container holds int, got string
```

## Deque removeFirstOccurrence with incompatible element type reports E0235

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def dq = java.util.ArrayDeque of string()
dq.add("a")
assert(not dq.removeFirstOccurrence(42))
```

```error
Incompatible element type for 'removeFirstOccurrence': container holds string, got int
```

## Collection removeAll with incompatible collection element type reports E0235

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def xs = list(1, 2, 3)
assert(not xs.removeAll(set("a", "b")))
```

```error
Incompatible element type for 'removeAll': container holds int, got string
```

## Map get with incompatible key type reports E0235

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
assert(m.get(99) == null)
```

```error
Incompatible key type for 'get': container holds string, got int
```

## Map containsValue with incompatible value type reports E0235

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
assert(not m.containsValue("one"))
```

```error
Incompatible value type for 'containsValue': container holds int, got string
```

## Map two-arg remove(key, value) with incompatible value type reports E0235

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
assert(not m.remove("a", "one"))
```

```error
Incompatible value type for 'remove': container holds int, got string
```

## Modifying collection with itself in removeAll reports E0235

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def xs = list(1, 2)
discard(xs.removeAll(xs))
```

```error
Modifying collection with itself in 'removeAll'
```

## Modifying field collection with itself in retainAll reports E0235 while containsAll is clean

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Holder = class (def xs: mut shared list of int) (
    def ok = fn mut shared io (): bool -> (this.xs.containsAll(this.xs))
    def bad = fn mut shared io (): bool -> (this.xs.retainAll(this.xs))
)
assert(Holder(list(1)).ok())
```

```error
Modifying collection with itself in 'retainAll'
```

## Ambiguous list.remove on list of int warns W0006 while explicit index opt-outs stay clean

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'list'
def xs = list(10, 20, 30, 40)
discard(xs.remove(0))
discard(xs.remove(int(0)))
discard(xs.remove(xs.size() - 1))
discard(literally (xs.remove(0)))
assert(xs == list of int())
```

```stderr
Warning: Ambiguous list.remove call on list of int (resolves to index removal)
```

## Duplicate set and map literal keys emit W0007 across scalar, negative, and enum constants

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: char literal
def s1 = set(1, -2, -2)
def s2 = sortedset(-5L, -5L)
def s3 = set(true, true)
def s4 = set('a', 'a')
def s5 = set(null, null)
def s6 = set(Color.R, Color.R)
def m1 = map(entry("k", 1), entry(value: 2, key: "k"))
assert(s1.size() + s2.size() + s3.size() + s4.size() + s5.size() + s6.size() + m1.size() == 8)
```

```stderr
Warning: Duplicate set element in set(...): -2
Warning: Duplicate set element in sortedset(...): -5L
Warning: Duplicate set element in set(...): true
Warning: Duplicate set element in set(...): 'a'
Warning: Duplicate set element in set(...): null
Warning: Duplicate set element in set(...): Color.R
Warning: Duplicate map key in map(...): "k"
```

## Redundant and impossible container/string/array/tuple/CharSequence size comparisons emit W0004

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'list'
def check = fn (xs: list of int, m: map of (string, int), s: string, a: array of int, cs: java.lang.CharSequence, t: tuple of (int, int)): bool -> (
    (xs.size() >= 0) and (0 <= m.size()) and not (s.length() < 0) and not (0 > a.size()) and (cs.length() >= 0) and (t.size() >= 0)
)
assert(check(list(1), map(entry("a", 1)), "hi", array.of(1), "cs", tuple(1, 2)))
```

```stderr
Warning: Redundant size comparison: xs.size() is always >= 0
Warning: Redundant size comparison: m.size() is always >= 0
Warning: Impossible size comparison: s.length() is never < 0
Warning: Impossible size comparison: a.size() is never < 0
Warning: Redundant size comparison: cs.length() is always >= 0
Warning: Redundant size comparison: t.size() is always >= 0
```

## Explicit parenthesized receiver and RHS size offset on List of int stay clean

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'int'
;; skip wasm, native: not portable: java.util.ArrayList
def jl: mut java.util.List of int = java.util.ArrayList()
discard(jl.add(10))
discard(jl.add(20))
discard(((jl)).remove((int(0))))
discard(jl.remove(-1 + jl.size()))
assert(jl.isEmpty())
```

## Incompatible map value lookups and disjoint map or entry equality report E0235 and E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def m = map(entry("a", 1))
def b1 = m.containsValue("bad")
def b2 = m.remove("a", "bad")
def b3 = map(entry("a", 1)) == map(entry("a", "x"))
def b4 = (entry("a", 1) == entry("a", "x")) or (entry("a", 1) == entry(1, 1))
assert(b1 or b2 or b3 or b4)
```

```error
Incompatible value type for 'containsValue': container holds int, got string
```

## Disjoint list-vs-set, array, and tuple equality reports E0234

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def b1 = (set(1) == list(1)) or (list(1) == set(1))
def b2 = (array of int).of(1) == (array of string).of("a")
def b3 = tuple(1, "a") == tuple(1, 2)
assert(b1 or b2 or b3)
```

```error
Incompatible equality comparison: set of int and list of int can never be equal
```

## Duplicate set elements with spread warn W0007 while helper entries in map stay clean

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'entry'
def mkEntry = fn (): shared entry of (string, int) -> (entry("x", 1))
def m = map(mkEntry(), entry("k", 3), entry("k", 4))
def s = set(...tuple(9), 7, 7)
assert(m.size() + s.size() == 4)
```

```stderr
Warning: Duplicate map key in map(...): "k"
Warning: Duplicate set element in set(...): 7
```
