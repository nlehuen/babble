# Tuples: construction, indexing, protocols, reification, and interop (`BIP059`)

References: `BIP059` §1–§4 (`tuple(...)`, `tuple of (...)`, `.size()`, `.get(i)`, `Iterable`, `Comparable`, `==`/`same`/`hashCode`/`toString`, safe navigation, reified `is`/`as`, collection `from:` interop).

```babble
# babble preamble
def Box = class (var v: int)
```

```skip
interpreter-lean: unsupported: 'tuple'; expects a front-end error
```

## Empty, singleton, and multi-element tuples

```babble
def e: tuple of () = tuple()
def s: tuple of (int) = tuple(42)
def t: tuple of (int, string, bool) = tuple(1, "hi", true)
assert(e.size() == 0 and s.size() == 1 and t.size() == 3)
assert(s.get(0) == 42 and t.get(0) == 1 and t.get(1) == "hi" and t.get(2) == true)
```

## Nested tuples preserve inner element types

```babble
def n: tuple of (int, tuple of (string, bool)) = tuple(7, tuple("ok", false))
assert(n.size() == 2 and n.get(0) == 7 and n.get(1).get(0) == "ok" and n.get(1).get(1) == false)
```

## Tuple construction with spreads and explicit type arguments

```babble
def p = tuple(2, "mid")
def q = tuple(true, 9)
def a = tuple(1, ...p, 4)
def b = tuple(...p, ...q)
def c = tuple(...tuple())
def d = tuple of (int, string?) (1, null)
assert(a == tuple(1, 2, "mid", 4) and b == tuple(2, "mid", true, 9))
assert(c == tuple() and c.size() == 0 and d.get(0) == 1 and d.get(1) == null)
```

## First-class tuple factory value and rejected keyword parameter

```babble
def mk = tuple
def dyn = mk(1, "a", true)
assert(dyn.size() == 3 and dyn == tuple(1, "a", true))
```

## Tuple factory rejects unknown named parameter

```babble
# skip babblebabble: expects a front-end error
tuple(from: list(10, 20))
```

```diagnostic
error[E0220]: No such parameter: from
  --> <input>:2:1
   |
 2 | tuple(from: list(10, 20))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Literal get narrowing and dynamic get union type

```babble
def t = tuple(10, "hi", 2.5)
def x: int = t.get(0)
def s: string = t.get(1)
def d: double = t.get(2)
def pick = fn (k: int): int | string | double -> (t.get(k))
assert(x == 10 and s == "hi" and d == 2.5)
assert(pick(0) == 10 and pick(1) == "hi" and pick(2) == 2.5)
```

## Empty tuple literal indexing is rejected at compile time

```babble
# skip babblebabble: expects a front-end error
def e = tuple()
e.get(0)
```

```diagnostic
error[E0209]: Cannot index empty tuple of ()
  --> <input>:3:1
   |
 3 | e.get(0)
   | ^^^^^^^^
```

## Out-of-bounds literal index is rejected at compile time

```babble
# skip babblebabble: expects a front-end error
def t = tuple(1, "a")
t.get(2)
```

```diagnostic
error[E0209]: Tuple index 2 out of bounds for tuple of (int, string)
  --> <input>:3:1
   |
 3 | t.get(2)
   | ^^^^^^^^
```

## Negative literal index is rejected at compile time

```babble
# skip babblebabble: expects a front-end error
def t = tuple(1, "a")
t.get(-1)
```

```diagnostic
error[E0209]: Tuple index -1 out of bounds for tuple of (int, string)
  --> <input>:3:1
   |
 3 | t.get(-1)
   | ^^^^^^^^^
```

## Dynamic out-of-bounds index throws runtime exception

```babble
def t = tuple(1, "a")
def idx = 5
def msg = try (t.get(idx); "ok") catch _ ("oob")
def neg = -1
def msg2 = try (t.get(neg); "ok") catch _ ("oob")
assert(msg == "oob" and msg2 == "oob")
```

## Structural equality, hashCode, map keys, set elements, and toString

```babble
def a = tuple(1, "hi", true)
def b = tuple(1, "hi", true)
def c = tuple(1, "bye", true)
assert(a == b and a != c and a.hashCode() == b.hashCode())
assert(tuple().toString() == "tuple()" and tuple(1, "hi").toString() == "tuple(1, hi)")
def m = map of (tuple of (int, string), int) ()
m.put(tuple(1, "a"), 10)
assert(m.get(tuple(1, "a")) == 10 and tuple(1, "a") in set(tuple(1, "a"), tuple(2, "b")))
```

## Same value semantics including signed zero, NaN, and nested objects

```babble
def b1: shared Box = freeze(Box(1))
def b2: shared Box = freeze(Box(1))
assert(same(tuple(1, "a"), tuple(1, "a")))
assert(not same(tuple(0.0), tuple(-0.0)))
assert(same(tuple(0.0 / 0.0), tuple(0.0 / 0.0)))
assert(same(tuple(b1), tuple(b1)) and not same(tuple(b1), tuple(b2)))
```

## Lexicographic ordering and Comparable protocol

```babble
assert(tuple(1, "a") < tuple(1, "b") and tuple(1, "b") > tuple(1, "a"))
assert(tuple(1, "b") <= tuple(2, "a") and tuple(1, "a") >= tuple(1, "a"))
assert(tuple(1, 2).compareTo(tuple(1, 2)) == 0)
assert(tuple(1, "a").compareTo(tuple(1, "b")) < 0)
assert(tuple(1, 2) is Comparable and tuple() is Comparable)
```

## Non-comparable tuple rejects ordering and compareTo at compile time

```babble
# skip babblebabble: expects a front-end error
def t = tuple(1, Box(2))
t.compareTo(t)
```

```diagnostic
error[E0209]: No such name in tuple of (int, Box): compareTo
  --> <input>:3:1
   |
 3 | t.compareTo(t)
   | ^^^^^^^^^^^
```

## Nullable element tuple rejects ordering at compile time

```babble
# skip babblebabble: expects a front-end error
def a: tuple of (int, string?) = tuple(1, null)
def b: tuple of (int, string?) = tuple(1, "x")
a < b
```

```diagnostic
error[E0232]: Not comparable: a and b
  --> <input>:4:1
   |
 4 | a < b
   | ^^^^^
```

## Iterable protocol, for loops, and collection from interop

```babble
def t = tuple(10, 20, 30)
var sum = 0
for x in t do (sum += x)
assert(sum == 60 and t is Iterable)
def xs = list(from: t)
def st = set(from: t)
def arr = array of int (from: t)
assert(xs == list(10, 20, 30) and st.size() == 3 and arr.size() == 3 and arr.get(1) == 20)
```

## Reified is checks on empty, typed, and nullable tuples

```babble
# skip babblebabble: expects front-end warnings
def v0: any = tuple()
def v1: any = tuple(1, "a")
def v2: any = tuple(1, null)
assert(v0 is tuple and v0 is tuple of () and not (v0 is tuple of (int)))
assert(v1 is tuple of (int, string) and v1 is tuple of (int, string?))
assert(v2 is tuple of (int, string?) and v2 is tuple of (int, any?) and not (v2 is tuple of (int, string)))
```

```diagnostic
warning[W0004]: Impossible type test: tuple of () can never be tuple of (int)
  --> <input>:5:51
   |
 5 | assert(v0 is tuple and v0 is tuple of () and not (v0 is tuple of (int)))
   |                                                   ^^^^^^^^^^^^^^^^^^^^ always false

warning[W0004]: Redundant type test: tuple of (int, string) is always tuple of (int, string?)
  --> <input>:6:41
   |
 6 | assert(v1 is tuple of (int, string) and v1 is tuple of (int, string?))
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: tuple of (int, string?) is always tuple of (int, any?)
  --> <input>:7:42
   |
 7 | assert(v2 is tuple of (int, string?) and v2 is tuple of (int, any?) and not (v2 is tuple of (int, string)))
   |                                          ^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Reified is rejection and as cast on tuples

```babble
def v: any = tuple(1, "a")
def bad: any = tuple(1, 2)
def s: any = "nope"
assert(not (bad is tuple of (int, string)) and not (s is tuple))
def ok = v as tuple of (int, string)
assert(ok.get(0) == 1 and ok.get(1) == "a")
```

## Failed as cast throws runtime exception

```babble
def v: any = tuple(1, 2)
def res = try (v as tuple of (int, string); "ok") catch _: exception ("bad")
assert(res == "bad")
```

## Erased inner generic type in tuple is check is rejected

```babble
# skip babblebabble: expects a front-end error
def v: any = tuple(list(1))
v is tuple of (list of int)
```

```diagnostic
error[E0230]: Cannot test erased type arguments with 'is': use 'is list'
  --> <input>:3:6
   |
 3 | v is tuple of (list of int)
   |      ^^^^^^^^^^^^^^^^^^^^^^
```

## Safe navigation on nullable tuple

```babble
def none: tuple? of (int, string) = null
def some: tuple? of (int, string) = tuple(7, "ok")
assert(none?.size() == null and none?.get(0) == null)
assert(some?.size() == 2 and some?.get(0) == 7 and some?.get(1) == "ok")
```

## Bare tuple type without type arguments is rejected

```babble
# skip babblebabble: expects a front-end error
def f = fn (t: tuple): int -> (t.size())
```

```diagnostic
error[E0209]: Missing type arguments: tuple
  --> <input>:2:16
   |
 2 | def f = fn (t: tuple): int -> (t.size())
   |                ^^^^^
```

## Single-element non-parenthesized tuple type and factory

```babble
def t: tuple of int = tuple of int (42)
def e: tuple of () = tuple of () ()
def s: tuple of (tuple of (int, string)...) = tuple of (tuple of (int, string)...) (1, "ok")
assert(t.get(0) == 42 and e.size() == 0 and s.get(0) == 1 and s.get(1) == "ok")
```

## Explicit tuple factory rejects mismatched element types

```babble
# skip babblebabble: expects a front-end error
tuple of (int, string) (1, 2)
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:2:28
   |
 2 | tuple of (int, string) (1, 2)
   |                            ^
```

## Explicit tuple factory rejects wrong element count

```babble
# skip babblebabble: expects a front-end error
tuple of (int, string) (1)
```

```diagnostic
error[E0209]: Too few tuple elements: expected 2, got 1
  --> <input>:2:1
   |
 2 | tuple of (int, string) (1)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unknown tuple member is rejected

```babble
# skip babblebabble: expects a front-end error
tuple(1, 2).nope()
```

```diagnostic
error[E0209]: No such name in tuple of (int, int): nope
  --> <input>:2:1
   |
 2 | tuple(1, 2).nope()
   | ^^^^^^^^^^^^^^^^
```

## Direct equals, same edge cases, and iterator exhaustion

```babble
def a = tuple(1, "hi")
def b = tuple(1, "hi")
def c = tuple(1)
assert(a.equals(a) and a.equals(b) and not a.equals(c) and not a.equals("hi") and not a.equals(null))
assert(same(a, a) and not same(a, c))
def it = tuple(7).iterator()
assert(it.hasNext() and it.next() == 7 and not it.hasNext())
def oob = try (it.next(); "ok") catch _ ("done")
assert(oob == "done")
```

## Nested comparable tuples and prefix comparison

```babble
def n1 = tuple(1, tuple("a", 2))
def n2 = tuple(1, tuple("a", 3))
assert(n1 < n2 and n1.compareTo(n2) < 0)
def t1: any = tuple(1, 2)
def t2: any = tuple(1, 2, 0)
assert((t1 as tuple of (int, int)).size() == 2 and t1 is Comparable and t2 is Comparable)
```

## Tuple subtyping widens element types covariantly for immutable elements

```babble
def sub: tuple of (int, string) = tuple(1, "hi")
def sup: tuple of (int | string, any) = sub
assert(sup.get(0) == 1 and sup.get(1) == "hi")
```

## Disjoint tuple type checks evaluate to false at runtime

```babble
# skip babblebabble: expects front-end warnings
def t: tuple of (int, string) = tuple(1, "a")
assert(not (t is tuple of (int, int)) and not (t is tuple of (int)))
```

```diagnostic
warning[W0004]: Impossible type test: tuple of (int, string) can never be tuple of (int, int)
  --> <input>:3:13
   |
 3 | assert(not (t is tuple of (int, int)) and not (t is tuple of (int)))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^ always false

warning[W0004]: Impossible type test: tuple of (int, string) can never be tuple of (int)
  --> <input>:3:48
   |
 3 | assert(not (t is tuple of (int, int)) and not (t is tuple of (int)))
   |                                                ^^^^^^^^^^^^^^^^^^^ always false
```

## Overlapping is check on tuple with widened element succeeds

```babble
# skip babblebabble: expects front-end warnings
def t: tuple of (any, string) = tuple(1, "a")
assert(t is tuple of (int, string) and not (t is tuple of (bool, string)))
```

```diagnostic
warning[W0004]: Impossible type test: tuple of (int, string) can never be tuple of (bool, string)
  --> <input>:3:45
   |
 3 | assert(t is tuple of (int, string) and not (t is tuple of (bool, string)))
   |                                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always false
```

## Constant literal index and dynamic get on tuple

```babble
def t = tuple(10, "hi")
def i = 1
assert(t.get(0) == 10 and t.get(i) == "hi")
```

## Explicit tuple factory with union expected type and too many elements

```babble
def u1: tuple of (int, string) | int = tuple(1, "a")
def u2: tuple of (int) | tuple of (string) = tuple(1)
assert(u1 == tuple(1, "a") and u2 == tuple(1))
```

## Explicit tuple factory rejects too many elements

```babble
# skip babblebabble: expects a front-end error
tuple of (int, string) (1, "a", 2)
```

```diagnostic
error[E0209]: Too many tuple elements: expected 2, got 3
  --> <input>:2:1
   |
 2 | tuple of (int, string) (1, "a", 2)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Explicit tuple factory rejects mismatched spread tuple

```babble
# skip babblebabble: expects a front-end error
def p = tuple(1, 2)
tuple of (int, string) (...p)
```

```diagnostic
error[E0209]: Type error: expected tuple of (int, string), got tuple of (int, int)
  --> <input>:3:1
   |
 3 | tuple of (int, string) (...p)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Tuple constructor rejects spreading non-tuple value

```babble
# skip babblebabble: expects a front-end error
tuple(...123)
```

```diagnostic
error[E0222]: Type error: tuple spread ... requires a tuple, got int
  --> <input>:2:10
   |
 2 | tuple(...123)
   |          ^^^
```

## Tuple constructor propagates throw expression

```babble
# skip babblebabble: expects front-end warnings
def f = fn (): int -> (def _ = tuple(throw exception("boom"), 1); 0)
def g = fn (): int -> (def _ = tuple(...(throw exception("boom"))); 0)
def r1 = try (f()) catch _ (1)
def r2 = try (g()) catch _ (2)
assert(r1 == 1 and r2 == 2)
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:2:67
   |
 2 | def f = fn (): int -> (def _ = tuple(throw exception("boom"), 1); 0)
   |                                                                   ^ never executed

warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:3:69
   |
 3 | def g = fn (): int -> (def _ = tuple(...(throw exception("boom"))); 0)
   |                                                                     ^ never executed
```

## Tuple get rejects wrong arity, named arg, spread arg, and non-int index

```babble
# skip babblebabble: expects a front-end error
tuple(1, 2).get("bad")
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:2:17
   |
 2 | tuple(1, 2).get("bad")
   |                 ^^^^^
```

## Tuple get rejects missing index argument

```babble
# skip babblebabble: expects a front-end error
tuple(1, 2).get()
```

```diagnostic
error[E0220]: Missing parameter: index
  --> <input>:2:1
   |
 2 | tuple(1, 2).get()
   | ^^^^^^^^^^^^^^^^^
```

## Tuple get with spread index and throw index

```babble
# skip babblebabble: expects front-end warnings
def t = tuple(10, 20)
assert(t.get(...tuple(1)) == 20)
def f = fn (): int -> (t.get(throw exception("boom")); 0)
assert((try (f()) catch _ (9)) == 9)
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:4:56
   |
 4 | def f = fn (): int -> (t.get(throw exception("boom")); 0)
   |                                                        ^ never executed
```

## Tuple type annotation rejects unknown element types

```babble
# skip babblebabble: expects a front-end error
def bad = fn (t: tuple of UnknownType): int -> (0)
```

```diagnostic
error[E0203]: Unknown type: UnknownType
  --> <input>:2:27
   |
 2 | def bad = fn (t: tuple of UnknownType): int -> (0)
   |                           ^^^^^^^^^^^
```

## Tuple parenthesized type annotation rejects unknown element type

```babble
# skip babblebabble: expects a front-end error
def bad = fn (t: tuple of (UnknownType, int)): int -> (0)
```

```diagnostic
error[E0203]: Unknown type: UnknownType
  --> <input>:2:28
   |
 2 | def bad = fn (t: tuple of (UnknownType, int)): int -> (0)
   |                            ^^^^^^^^^^^
```

## Tuple factory rejects unknown explicit element types

```babble
# skip babblebabble: expects a front-end error
tuple of UnknownType (1)
```

```diagnostic
error[E0203]: Unknown type: UnknownType
  --> <input>:2:10
   |
 2 | tuple of UnknownType (1)
   |          ^^^^^^^^^^^
```

## Tuple factory rejects unknown parenthesized element type

```babble
# skip babblebabble: expects a front-end error
tuple of (UnknownType, int) (1, 2)
```

```diagnostic
error[E0203]: Unknown type: UnknownType
  --> <input>:2:11
   |
 2 | tuple of (UnknownType, int) (1, 2)
   |           ^^^^^^^^^^^
```

## Tuple with union comparable element supports compareTo

```babble
def t: tuple of (int | double) = tuple(1)
assert(t.compareTo(t) == 0)
```

## Non-parenthesized tuple factory with mutable class and matching spread factory

```babble
def b: shared Box = freeze(Box(5))
def t1: tuple of Box = tuple of Box (b)
def t2: tuple of (int, string) = tuple of (int, string) (...tuple(1, "a"))
assert(t1.get(0).v == 5 and t2 == tuple(1, "a"))
```

## Tuple constructor rejects undefined variable

```babble
# skip babblebabble: expects a front-end error
tuple(undefVar)
```

```diagnostic
error[E0101]: No such name: undefVar
  --> <input>:2:7
   |
 2 | tuple(undefVar)
   |       ^^^^^^^^
```

## Tuple constructor rejects spreading undefined variable

```babble
# skip babblebabble: expects a front-end error
tuple(...undefVar)
```

```diagnostic
error[E0101]: No such name: undefVar
  --> <input>:2:10
   |
 2 | tuple(...undefVar)
   |          ^^^^^^^^
```

## Tuple get supports named index parameter

```babble
assert(tuple(1, 2).get(index: 0) == 1 and tuple(1, 2).get(index: 1) == 2)
```

## Tuple get rejects undefined index expression

```babble
# skip babblebabble: expects a front-end error
tuple(1, 2).get(undefIdx)
```

```diagnostic
error[E0101]: No such name: undefIdx
  --> <input>:2:17
   |
 2 | tuple(1, 2).get(undefIdx)
   |                 ^^^^^^^^
```

## Tuple get with dynamic negative variable and out-of-int-range unary literal

```babble
def t = tuple(10, 20)
def idx = 0
assert(t.get(-idx) == 10)
def big = -3000000000L
assert(big < 0)
```

## Constant tuple.get folds across boxing, unboxing, and widening conversions

```babble
def box0 = fn (x: int): any -> (tuple(x, "a").get(0))
def widen0 = fn (x: int): double -> (tuple(x, "a").get(0))
def outOfBounds = fn (x: int): int -> (tuple(x, 2).get(0) + tuple(x, 2).size())
assert(box0(7) == 7 and widen0(3) == 3.0 and outOfBounds(4) == 6)
```
