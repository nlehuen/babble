# Contextual built-in names: variables, types, shadowing, and redefinition errors (`BIP102`)

References: `BIP102-D1`–`BIP102-D5` (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`, `exception`).

```babble
# babble module=slice_mod.ba
export def Foo = record (v: int)
export def make = fn (x: int): Foo -> (Foo(x))
```

```babble
# babble module=export_mod.ba
export def map = fn (x: int): int -> (x + 1)
export def list = 42
```

## Contextual 'range' as def, var, param, and for-var alongside 'range of int'

```babble
# skip verifier-lean: outside the fragment: ranges as values
def r0: range of int = 1..3
def range = 4
def r1: range of int = 1..<range
def f = fn (range: int, r: range of int): int -> (
    var n = range
    for i in r do (n += i)
    for range in 1..2 do (def s: range of int = 0..<range; n += range + (if 0 in s then (1) else (0)))
    n
)
assert(2 in r1 and 4 not in r1 and f(1, r0) == 12)
```

## Contextual 'range' as var alongside 'range of int'

```babble
# skip verifier-lean: outside the fragment: ranges as values
var range = 2
range += 1
def s: range of int = 0..<range
assert(2 in s and range == 3)
```

## Contextual 'exception' as def, param, and for-var

```babble
# skip verifier-lean: Featherweight stuck on an operator on operands outside its types
def run = fn (e0: exception): int -> (
    def exception = 10
    def e1: exception = e0
    def f = fn (exception: int, e: exception): int -> (
        var n = exception
        for exception in 1..2 do (def x: exception = e; n += exception + (if x == e then (0) else (1)))
        n
    )
    f(3, e1) + exception
)
assert(run(exception("ok")) == 16)
```

## Contextual 'exception' as var and catch-var alongside 'exception' type annotation

```babble
# skip verifier-lean: outside the fragment: typed catch
def check = fn (e0: exception): bool -> (
    var exception = 1
    exception += 2
    def e1: exception = e0
    def r1 = try (throw e1) catch exception: exception (
        def c: exception = exception
        try (throw c) catch _: exception (1)
    )
    exception == 3 and r1 == 1
)
assert(check(exception("ok")))
```

## Contextual 'list' as def, var, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'list'
def run = fn (l0: list of int): int -> (
    def list = 1
    def l1: list of int = l0
    def f = fn (list: int, a: list of int): int -> (
        var n = list + a.size()
        for list in 0..0 do (def x: list of int = a; n += x.size() + list)
        n
    )
    f(list, l1) + (var list = 2; list += 1; def y: list of int = l0; list + y.size())
)
assert(run(list(1, 2)) == 10)
```

## Contextual 'set' as def, var, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'set'
def run = fn (s0: set of int): int -> (
    var set = 1; set += 1
    def s1: set of int = s0
    def f = fn (set: int, b: set of int): int -> (
        var n = set + b.size()
        for set in 0..0 do (def x: set of int = b; n += x.size() + set)
        n
    )
    f(set, s1) + (def set = 5; def y: set of int = s0; set + y.size())
)
assert(run(set(3, 4)) == 13)
```

## Contextual 'sortedset' as var, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'sortedset'
def run = fn (ss0: sortedset of int): int -> (
    var sortedset = 0; sortedset += 1; def ss1: sortedset of int = ss0
    def g = fn (sortedset: int, a: sortedset of int): int -> (
        var n = sortedset + a.size()
        for sortedset in 0..0 do (def x: sortedset of int = a; n += x.size() + sortedset)
        n
    )
    g(sortedset, ss1)
)
assert(run(sortedset(4)) == 3)
```

## Contextual 'entry' as def, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'entry'
def run = fn (e0: entry of (int, int)): int -> (
    def entry = 2; def e1: entry of (int, int) = e0
    def g = fn (entry: int, b: entry of (int, int)): int -> (
        var n = entry + b.getValue()
        for entry in 0..0 do (def x: entry of (int, int) = b; n += x.getKey() + entry)
        n
    )
    g(entry, e1)
)
assert(run(entry(1, 5)) == 8)
```

## Contextual 'map' as def, var, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'map'
def run = fn (m0: map of (int, int)): int -> (
    var map = 0; map += 1; def m1: map of (int, int) = m0
    def f = fn (map: int, a: map of (int, int)): int -> (
        var n = map + a.size()
        for map in 0..0 do (def x: map of (int, int) = a; n += x.size() + map)
        n
    )
    f(map, m1)
)
assert(run(map(entry(1, 2))) == 3)
```

## Contextual 'sortedmap' as def, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'sortedmap'
def run = fn (s0: sortedmap of (int, int)): int -> (
    def sortedmap = 2; def s1: sortedmap of (int, int) = s0
    def f = fn (sortedmap: int, b: sortedmap of (int, int)): int -> (
        var n = sortedmap + b.size()
        for sortedmap in 0..0 do (def x: sortedmap of (int, int) = b; n += x.size() + sortedmap)
        n
    )
    f(sortedmap, s1)
)
assert(run(sortedmap(entry(3, 4))) == 4)
```

## Contextual 'array' as def, var, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'array'
def run = fn (a0: array of int): int -> (
    def array = 1; def a1: array of int = a0
    def f = fn (array: int, a: array of int): int -> (
        var n = array + a.size()
        for array in 0..0 do (def x: array of int = a; n += x.size() + array)
        n
    )
    f(array, a1) + (var array = 2; array += 1; def y: array of int = a0; array + y.size())
)
assert(run(array of int (2)) == 10)
```

## Contextual 'slice' as var, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'array'
def a0 = array of int (2)
def run = fn (s0: slice of int): int -> (
    var slice = 1; slice += 1; def s1: slice of int = s0
    def f = fn (slice: int, s: slice of int): int -> (
        var n = slice + s.size()
        for slice in 0..0 do (def x: slice of int = s; n += x.size() + slice)
        n
    )
    f(slice, s1)
)
assert(run(a0.asSlice()) == 6)
```

## Contextual 'tuple' as var, param, and for-var

```babble
# skip interpreter-lean: unsupported: 'tuple'
def run = fn (t0: tuple of (int, int)): int -> (
    var tuple = 0; tuple += 1; def t1: tuple of (int, int) = t0
    def f = fn (tuple: int, a: tuple of (int, int)): int -> (
        var n = tuple + a.size()
        for tuple in 0..0 do (def x: tuple of (int, int) = a; n += x.size() + tuple)
        n
    )
    f(tuple, t1)
)
assert(run(tuple(1, 2)) == 5)
```

## Contextual 'tensor' as var, param, and for-var

```babble
# skip interpreter-lean, babblebabble: has no tensor runtime
def run = fn (x0: tensor of (int, 2)): int -> (
    var tensor = 1; tensor += 1; def x1: tensor of (int, 2) = x0
    def f = fn (tensor: int, b: tensor of (int, 2)): int -> (
        var n = tensor + b.rank()
        for tensor in 0..0 do (def x: tensor of (int, 2) = b; n += x.rank() + tensor)
        n
    )
    f(tensor, x1)
)
assert(run((tensor of (int, 2)).zeros()) == 4)
```

## Contextual 'flagset' as var, param, and for-var

```babble
# skip interpreter-lean: unsupported: flagset
def E = enum ( def A; def B )
def run = fn (f0: flagset of E): int -> (
    var flagset = 0; flagset += 1; def fs: flagset of E = f0
    def g = fn (flagset: int, s: flagset of E): int -> (
        var n = flagset + s.size()
        for flagset in 0..0 do (def x: flagset of E = s; n += x.size() + flagset)
        n
    )
    g(flagset, fs)
)
assert(run(flagset(E.A)) == 3)
```

## Unshadowed collection factory calls and of-type applications

```babble
# skip interpreter-lean: unsupported: 'list'
def xs = list of int (1, 2)
def ss = set of int (3)
def ys = sortedset of int (2, 1)
def m = map of (string, int) ()
def sm = sortedmap of (int, int) ()
def a = array of int (2)
def a2 = (array of int).of(4, 5)
assert(xs.size() == 2 and ss.size() == 1 and ys.size() == 2 and m.isEmpty() and sm.isEmpty() and a.size() == 2 and a2.size() == 2)
```

## Unshadowed case-is destructuring for list, array, and tuple

```babble
# skip interpreter-lean: unsupported: 'list'
def xs = list(1, 2, 3)
def a = (array of int).of(4, 5)
def t = tuple(7, "hi")
def p = match xs case is list(def h, ...def tail) then (h + tail.size()) else (0)
def q = match a case is array(def x, def y) then (x + y) else (0)
def r = match t case is tuple(def u, def v) then (u + v.length())
assert(p == 3 and q == 9 and r == 9)
```

## Unshadowed tensor factory and flagset of-type application

```babble
# skip interpreter-lean, babblebabble: has no tensor runtime
def E = enum ( def A; def B )
def x = (tensor of (float, 2)).ones()
def fs = flagset of E ()
def e = entry of (string, int) ("k", 3)
assert(x.rank() == 1 and fs.isEmpty() and e.getValue() == 3)
```

## Type positions (is, as, case is) for array and slice under shadowing

```babble
# skip interpreter-lean: unsupported: 'is'
def check = fn (a0: array of int): bool -> (
    def array = 42; def slice = 42
    def a: any = a0
    def s: slice of int = (a as array of int).asSlice()
    def m1 = match a case is array(def x, def y) then (x == 3 and y == 4) else (false)
    a is array of int and s.size() == 2 and m1 and array == 42 and slice == 42
)
assert(check((array of int).of(3, 4)))
```

## Type positions (is, as, case is) for tuple under shadowing

```babble
# skip interpreter-lean: unsupported: 'is'
def check = fn (t0: tuple of (int, int)): bool -> (
    def tuple = 42
    def t: any = t0; def t2: any = t0
    def m = match t case is tuple(def x, def y) then (x == 5 and y == 6) else (false)
    t is tuple and (t2 as tuple of (int, int)).get(0) == 5 and m and tuple == 42
)
assert(check(tuple(5, 6)))
```

## Type positions (is, as, case is) for flagset under shadowing

```babble
# skip interpreter-lean: unsupported: 'is'
def E = enum ( def A; def B )
def check = fn (f0: flagset of E): bool -> (
    def flagset = 42
    def f1: any = f0; def f2: any = f0
    def m = match f1 case is flagset of E then (1) else (0)
    f1 is flagset of E and (f2 as flagset of E) == f0 and m == 1 and flagset == 42
)
assert(check(flagset(E.A)))
```

## Type positions (is, as, case def) for exception under shadowing

```babble
# skip interpreter-lean: unsupported: 'is'
def check = fn (e0: exception): bool -> (
    def exception = 42
    def e1: any = e0; def e2: any = e0
    def m1 = match e1 case def ex: exception then (ex.getMessage()!) else ("")
    def m2 = try (throw (e2 as exception)) catch _: exception (9)
    e1 is exception and m1 == "boom" and m2 == 9 and exception == 42
)
assert(check(exception("boom")))
```

## Qualified type through an import and module exports with built-in names

```babble
# skip interpreter-lean: unsupported: virtual modules
def slice = import("slice_mod.ba")
def exMod = import("export_mod.ba")
def accept = fn (x: slice.Foo): int -> (x.v)
def x: slice.Foo = slice.make(7)
assert(accept(x) == 7 and exMod.map(exMod.list) == 43)
```

## Class and record members do not shadow built-in factories

```babble
# skip interpreter-lean: unsupported: 'class'
def Holder = class (def list: int) (
    def set = fn (): set of int -> (set(this.list))
    def getBoth = fn (): int -> (this.set().size() + set(1, 2).size() + list(this.list).size())
)
def Pair = record (array: int, map: int) (
    def sum = fn (): int -> (this.array + this.map + (array of int).of(this.array).size())
)
assert(Holder(5).getBoth() == 4 and Pair(2, 3).sum() == 6)
```

## Non-user-type built-in value bindings remain allowed under BIP102-D4

```babble
# skip interpreter-lean: unsupported: 'set'
def list = set
def slice = int
def s = list(1, 2)
assert(s.size() == 2 and slice("7") == 7)
```

## Shadowing slice with array factory preserves built-in slice type

```babble
# skip interpreter-lean: unsupported: 'array'
def slice = array
def s = slice of int (3)
def a1: any = s.asSlice()
def a2: any = s.asSlice()
assert(s.size() == 3 and a1 is slice of int and (a2 as slice of int).size() == 3)
```

## Error: Unshadowed 'range' in expression position fails with E0101

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def x = range
```

```diagnostic
error[E0101]: No such name: range
  --> <input>:1:9
   |
 1 | def x = range
   |         ^^^^^
```

## Error: Forward reference to shadowed 'list' fails rather than calling factory

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (): int -> (
    def xs = list(1)
    def list = 42
    xs.size() + list
)
```

```diagnostic
error[E0214]: list is not callable
  --> <input>:2:14
   |
 2 |     def xs = list(1)
   |              ^^^^^^^
 3 |     def list = 42
   |         ---- 'list' defined here
   |
   = note: 'list' hides the built-in 'list' factory in this scope
```

## Error: Calling shadowed built-in factory attaches shadowing note and def span

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def list = 42
def x = list(1)
```

```diagnostic
error[E0214]: list is not callable
  --> <input>:2:9
   |
 1 | def list = 42
   |     ---- 'list' defined here
 2 | def x = list(1)
   |         ^^^^^^^
   |
   = note: 'list' hides the built-in 'list' factory in this scope
```

## Error: Type-applying shadowed built-in attaches shadowing note and param span

```babble
# skip babblebabble: reports a different diagnostic: secondary span covers full param declaration
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (set: int): int -> (
    def s = set of int (1)
    s.size() + set
)
```

```diagnostic
error[E0230]: set is not generic
  --> <input>:2:20
   |
 1 | def f = fn (set: int): int -> (
   |             --- 'set' defined here
 2 |     def s = set of int (1)
   |                    ^^^
   |
   = note: 'set' hides the built-in 'set' factory in this scope
```

## Error: Calling shadowed built-in in for-loop attaches shadowing note and for span

```babble
# skip babblebabble: reports a different diagnostic: secondary span covers full for declaration
# skip interpreter-lean: expects a compile-time diagnostic
for tuple in 0..<1 do (
    def t = tuple(1, 2)
)
```

```diagnostic
error[E0214]: tuple is not callable
  --> <input>:2:13
   |
 1 | for tuple in 0..<1 do (
   |     ----- 'tuple' defined here
 2 |     def t = tuple(1, 2)
   |             ^^^^^^^^^^^
   |
   = note: 'tuple' hides the built-in 'tuple' factory in this scope
```

## Error: Type parameter cannot use a built-in type name (E0107)

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def f of list = fn (x: int): int -> (x)
def g of slice = fn (x: int): int -> (x)
def h of flagset = fn (x: int): int -> (x)
```

```diagnostic
error[E0107]: Built-in type name 'list' cannot be used as a type parameter
  --> <input>:1:10
   |
 1 | def f of list = fn (x: int): int -> (x)
   |          ^^^^

error[E0107]: Built-in type name 'slice' cannot be used as a type parameter
  --> <input>:2:10
   |
 2 | def g of slice = fn (x: int): int -> (x)
   |          ^^^^^

error[E0107]: Built-in type name 'flagset' cannot be used as a type parameter
  --> <input>:3:10
   |
 3 | def h of flagset = fn (x: int): int -> (x)
   |          ^^^^^^^
```

## Error: Class, record, enum, and interface cannot use built-in names (E0107)

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def list = class ()
export def map = record (x: int)
def flagset = enum ( def A )
def exception = interface ()
```

```diagnostic
error[E0107]: Built-in type name 'list' cannot be redefined as a type
  --> <input>:1:5
   |
 1 | def list = class ()
   |     ^^^^

error[E0107]: Built-in type name 'map' cannot be redefined as a type
  --> <input>:2:12
   |
 2 | export def map = record (x: int)
   |            ^^^

error[E0107]: Built-in type name 'flagset' cannot be redefined as a type
  --> <input>:3:5
   |
 3 | def flagset = enum ( def A )
   |     ^^^^^^^

error[E0107]: Built-in type name 'exception' cannot be redefined as a type
  --> <input>:4:5
   |
 4 | def exception = interface ()
   |     ^^^^^^^^^
```

## Error: Type alias cannot use a built-in name (E0107)

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def slice = type int
```

```diagnostic
error[E0107]: Built-in type name 'slice' cannot be redefined as a type
  --> <input>:1:5
   |
 1 | def slice = type int
   |     ^^^^^
```

## Error: Indirect alias to local type with built-in name fails with E0107

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Foo = class (x: int)
def list = Foo
```

```diagnostic
error[E0107]: Built-in type name 'list' cannot be redefined as a type
  --> <input>:2:5
   |
 2 | def list = Foo
   |     ^^^^
```

## Error: Indirect alias to imported type with built-in name fails with E0107

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def slice = import("slice_mod.ba")
def map = slice.Foo
```

```diagnostic
error[E0107]: Built-in type name 'map' cannot be redefined as a type
  --> <input>:2:5
   |
 2 | def map = slice.Foo
   |     ^^^
```
