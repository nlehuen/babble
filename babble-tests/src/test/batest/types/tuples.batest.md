# Tuples: construction, indexing, protocols, reification, and interop (`BIP059`)

References: `BIP059` §1–§4 (`tuple(...)`, `tuple of (...)`, `.size()`, `.get(i)`, `Iterable`, `Comparable`, `==`/`same`/`hashCode`/`toString`, safe navigation, reified `is`/`as`, collection `from:` interop).

```babble
;; babble preamble
def Box = class (var v: int) ()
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
tuple(from: list(10, 20))
```

```error
No such parameter: from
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
def e = tuple()
e.get(0)
```

```error
Cannot index empty tuple of ()
```

## Out-of-bounds literal index is rejected at compile time

```babble
def t = tuple(1, "a")
t.get(2)
```

```error
Tuple index 2 out of bounds for tuple of (int, string)
```

## Negative literal index is rejected at compile time

```babble
def t = tuple(1, "a")
t.get(-1)
```

```error
Tuple index -1 out of bounds for tuple of (int, string)
```

## Dynamic out-of-bounds index throws runtime exception

```babble
def t = tuple(1, "a")
def idx = 5
def msg = try (t.get(idx); "ok") catch e then ("oob")
def neg = -1
def msg2 = try (t.get(neg); "ok") catch e then ("oob")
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
def t = tuple(1, Box(2))
t.compareTo(t)
```

```error
No such name in tuple of (int, Box): compareTo
```

## Nullable element tuple rejects ordering at compile time

```babble
def a: tuple of (int, string?) = tuple(1, null)
def b: tuple of (int, string?) = tuple(1, "x")
a < b
```

```error
Not comparable: a and b
```

## Iterable protocol, for loops, and collection from interop

```babble
def t = tuple(10, 20, 30)
var sum = 0
for x in t then (sum += x)
assert(sum == 60 and t is Iterable)
def xs = list(from: t)
def st = set(from: t)
def arr = array of int (from: t)
assert(xs == list(10, 20, 30) and st.size() == 3 and arr.size() == 3 and arr.get(1) == 20)
```

## Reified is checks on empty, typed, and nullable tuples

```babble
def v0: any = tuple()
def v1: any = tuple(1, "a")
def v2: any = tuple(1, null)
assert(v0 is tuple and v0 is tuple of () and not (v0 is tuple of (int)))
assert(v1 is tuple of (int, string) and v1 is tuple of (int, string?))
assert(v2 is tuple of (int, string?) and v2 is tuple of (int, any?) and not (v2 is tuple of (int, string)))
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
def res = try (v as tuple of (int, string); "ok") catch e: exception then ("bad")
assert(res == "bad")
```

## Erased inner generic type in tuple is check is rejected

```babble
def v: any = tuple(list(1))
v is tuple of (list of int)
```

```error
Cannot test erased type arguments with 'is': use 'is list'
```

## Safe navigation on nullable tuple

```babble
def none: (tuple of (int, string))? = null
def some: (tuple of (int, string))? = tuple(7, "ok")
assert(none?.size() == null and none?.get(0) == null)
assert(some?.size() == 2 and some?.get(0) == 7 and some?.get(1) == "ok")
```

## Bare tuple type without type arguments is rejected

```babble
def f = fn (t: tuple): int -> (t.size())
```

```error
Missing type arguments: tuple
```
