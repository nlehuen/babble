# Collection and array factory calls, named arguments, and natural comparables

References: `BIP008` (typing & collections), `BIP012` (`of` syntax), `analysis.CollectionCallChecker`.

```babble
# babble preamble
def Tag = class (def n: int)
```

```skip
interpreter-lean: expects a front-end error; unsupported: 'array'; unsupported: 'list'; unsupported: 'entry'; unsupported: 'sortedset';...
```

## Empty array.of inferred from expected array type

```babble
def a: array of int = array.of()
def b: array of string = array.of()
assert(a.size() == 0 and b.size() == 0)
```

## array.of with named argument fails

```babble
# skip babblebabble: accepts an invalid program
array.of(size: 1)
```

```diagnostic
error[E0220]: No such parameter: size
  --> <input>:2:1
   |
 2 | array.of(size: 1)
   | ^^^^^^^^^^^^^^^^^
```

## Empty array.of without expected type fails

```babble
# skip babblebabble: accepts an invalid program
def a = array.of()
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for array
  --> <input>:2:9
   |
 2 | def a = array.of()
   |         ^^^^^^^^^^
```

## Empty array.of with generic expected element fails

```babble
# skip babblebabble: accepts an invalid program
def empty of T = fn (): array of T -> ( array.of() )
```

```diagnostic
error[E0232]: Generic array creation: array of T
  --> <input>:2:41
   |
 2 | def empty of T = fn (): array of T -> ( array.of() )
   |                                         ^^^^^^^^^^
```

## array.of on shared type variable fails generic array creation

```babble
# skip babblebabble: accepts an invalid program
def wrap of T = fn (x: shared T) -> ( array.of(x) )
```

```diagnostic
error[E0232]: Generic array creation: array of T
  --> <input>:2:39
   |
 2 | def wrap of T = fn (x: shared T) -> ( array.of(x) )
   |                                       ^^^^^^^^^^^
```

## array.of falls back to join when expected element is incompatible

```babble
# skip babblebabble: reports a different diagnostic
def a: array of string = array.of(1, 2)
```

```diagnostic
error[E0232]: Type error: expected array of string, got array of int
  --> <input>:2:26
   |
 2 | def a: array of string = array.of(1, 2)
   |                          ^^^^^^^^^^^^^^
```

## array() with no arguments reports missing size

```babble
# skip babblebabble: accepts an invalid program
(array of int)()
```

```diagnostic
error[E0220]: Missing parameter: size
  --> <input>:2:1
   |
 2 | (array of int)()
   | ^^^^^^^^^^^^^^^^
```

## array() with too many arguments reports arity error

```babble
# skip babblebabble: accepts an invalid program
(array of int)(1, 2, 3)
```

```diagnostic
error[E0220]: Too many parameters: 2 declared, 3 given
  --> <input>:2:1
   |
 2 | (array of int)(1, 2, 3)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## array(from: non-iterable) reports type error

```babble
# skip babblebabble: accepts an invalid program
array(from: 42)
```

```diagnostic
error[E0232]: Type error: expected iterable or array, got int
  --> <input>:2:13
   |
 2 | array(from: 42)
   |             ^^
```

## array of int(from: list of string) reports element type mismatch

```babble
# skip babblebabble: accepts an invalid program
(array of int)(from: list("a", "b"))
```

```diagnostic
error[E0201]: Type error: expected int elements, got string
  --> <input>:2:22
   |
 2 | (array of int)(from: list("a", "b"))
   |                      ^^^^^^^^^^^^^^
```

## array(from: generic list) rejects generic array creation

```babble
# skip babblebabble: accepts an invalid program
def copy of T = fn (xs: list of T) -> ( array(from: xs) )
```

```diagnostic
error[E0232]: Generic array creation: array of T
  --> <input>:2:41
   |
 2 | def copy of T = fn (xs: list of T) -> ( array(from: xs) )
   |                                         ^^^^^^^^^^^^^^^
```

## array(n) with generic expected element fails

```babble
# skip babblebabble: accepts an invalid program
def alloc of T = fn (n: int): array of T -> ( array(n) )
```

```diagnostic
error[E0232]: Generic array creation: array of T
  --> <input>:2:47
   |
 2 | def alloc of T = fn (n: int): array of T -> ( array(n) )
   |                                               ^^^^^^^^
```

## array(n) without type hint reports missing type

```babble
# skip babblebabble: accepts an invalid program
def a = array(3)
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for array
  --> <input>:2:9
   |
 2 | def a = array(3)
   |         ^^^^^^^^
```

## array with unknown named parameter fails

```babble
# skip babblebabble: accepts an invalid program
(array of int)(size: 3)
```

```diagnostic
error[E0220]: No such parameter: size
  --> <input>:2:1
   |
 2 | (array of int)(size: 3)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Expected Iterable, Collection, Set, and Map hints infer empty factories

```babble
# skip babblebabble: uses Java classes
def it: java.lang.Iterable of int = list()
def col: java.util.Collection of string = set()
def ss: java.util.Set of int = sortedset()
def sm: java.util.Map of (string, int) = sortedmap()
assert(not it.iterator().hasNext() and col.isEmpty() and ss.isEmpty() and sm.isEmpty())
```

## entry accepts key: with positional or named value:

```babble
def e1 = entry(key: "a", value: 1)
def e2 = entry(key: "b", 2)
assert(e1.getKey() == "a" and e1.getValue() == 1 and e2.getKey() == "b" and e2.getValue() == 2)
```

## entry rejects duplicate key: parameter

```babble
# skip babblebabble: accepts an invalid program
entry(key: "a", key: "b")
```

```diagnostic
error[E0220]: No such parameter: key
  --> <input>:2:1
   |
 2 | entry(key: "a", key: "b")
   | ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## entry rejects unknown second parameter name

```babble
# skip babblebabble: accepts an invalid program
entry(key: "a", bad: 1)
```

```diagnostic
error[E0220]: No such parameter: bad
  --> <input>:2:1
   |
 2 | entry(key: "a", bad: 1)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## list(capacity:) without type hint fails

```babble
# skip babblebabble: accepts an invalid program
list(capacity: 8)
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for list
  --> <input>:2:1
   |
 2 | list(capacity: 8)
   | ^^^^^^^^^^^^^^^^^
```

## map(capacity:) without type hint fails

```babble
# skip babblebabble: accepts an invalid program
map(capacity: 8)
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for map
  --> <input>:2:1
   |
 2 | map(capacity: 8)
   | ^^^^^^^^^^^^^^^^
```

## sortedset(comparator: null) without type hint fails

```babble
# skip babblebabble: accepts an invalid program
sortedset(comparator: null)
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for sortedset
  --> <input>:2:1
   |
 2 | sortedset(comparator: null)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## sortedmap(comparator:) without value hint fails

```babble
# skip babblebabble: accepts an invalid program
sortedmap(comparator: fn (a: string, b: string): int -> ( a.compareTo(b) ))
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for sortedmap
  --> <input>:2:1
   |
 2 | sortedmap(comparator: fn (a: string, b: string): int -> ( a.compareTo(b) ))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## sortedset with null comparator uses natural ordering and accepts swapped from:

```babble
# skip wasm: not portable: java.util.Comparator
def s1 = (sortedset of int)(from: list(2, 1), comparator: null)
def s2 = sortedset(comparator: null, from: list(3, 1, 2))
def s3 = sortedset(comparator: fn (a: int, b: int): int -> ( b - a ), from: list(1, 3, 2))
assert(s1.first() == 1 and s2.first() == 1 and s3.first() == 3)
```

## sortedset with null comparator rejects non-Comparable type

```babble
# skip babblebabble: expects an error outside the portable checker's scope
(sortedset of Tag)(comparator: null)
```

<!-- # QUESTIONABLE: Non-Comparable element type (E0222) also emits redundant E0233 for comparator: null -->

```diagnostic
error[E0222]: Type error: Tag is not Comparable (pass comparator: ...)
  --> <input>:2:1
   |
 2 | (sortedset of Tag)(comparator: null)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0233]: Type error: expected java.util.Comparator(Tag), got null
  --> <input>:2:32
   |
 2 | (sortedset of Tag)(comparator: null)
   |                                ^^^^
```

## sortedset with bad from: and comparator: reports from type error

```babble
# skip babblebabble: expects an error outside the portable checker's scope
sortedset(from: 42, comparator: null)
```

```diagnostic
error[E0233]: Type error: expected java.lang.Iterable, got int
  --> <input>:2:17
   |
 2 | sortedset(from: 42, comparator: null)
   |                 ^^
```

## Explicit map and sortedmap of (K, V) check positional entries

```babble
def m = (map of (string, int))(entry("a", 1), entry("b", 2))
def sm = (sortedmap of (string, int))(entry("b", 2), entry("a", 1))
assert(m.get("b") == 2 and sm.firstKey() == "a")
```

## Positional non-entry argument to map reports expected entry

```babble
# skip babblebabble: accepts an invalid program
map(42)
```

```diagnostic
error[E0201]: Type error: expected entry, got int
  --> <input>:2:5
   |
 2 | map(42)
   |     ^^
```

## Integer and floating-point primitive scalars are naturally Comparable

```babble
def sb = sortedset(byte(2), byte(1))
def ss = sortedset(short(2), short(1))
def sl = sortedset(2L, 1L)
def sf = sortedset(2.0f, 1.0f)
def sd = sortedset(2.0, 1.0)
assert(sb.first() == byte(1) and ss.first() == short(1) and sl.first() == 1L and sf.first() == 1.0f and sd.first() == 1.0)
```

## Bool, char, and Comparable Java BigInteger are naturally Comparable

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.math.BigInteger.TEN
def sbo = sortedset(true, false)
def sc = sortedset('b', 'a')
def sbi = (sortedset of mut java.math.BigInteger)(java.math.BigInteger.TEN, java.math.BigInteger.ONE)
assert(not sbo.first() and sc.first() == 'a' and sbi.first() == java.math.BigInteger.ONE)
```

## Non-Comparable Java class rejected by sortedset

```babble
# skip babblebabble: uses Java classes
sortedset(java.lang.Object())
```

```diagnostic
error[E0222]: Type error: java.lang.Object is not Comparable (pass comparator: ...)
  --> <input>:2:1
   |
 2 | sortedset(java.lang.Object())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Array element type rejected by sortedset

```babble
# skip babblebabble: accepts an invalid program
sortedset(array.of(1, 2))
```

```diagnostic
error[E0222]: Type error: array of int is not Comparable (pass comparator: ...)
  --> <input>:2:1
   |
 2 | sortedset(array.of(1, 2))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^
```
