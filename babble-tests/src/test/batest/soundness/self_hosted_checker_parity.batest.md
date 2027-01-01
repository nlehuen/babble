# Invalid programs that both checkers reject

References: `BIP095` (`BIP095-I3`, `BIP095-I5`), `BIP032`, `BIP043`, `BIP078-D1`.

The self-hosted checker, which the editor and the playground use, accepted each of the invalid programs below. The valid ones show where the rules stop.

```babble
# babble preamble
def C = class (var v: int, var name: string?)
def take = fn (c: mut unique C): mut unique C -> (c)
def run = fn calling f (f: fn threadsafe (int): any?): void -> (f(1))
```

## A block ends the narrowing of a field it writes

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def c = C(1, "abc")
if c.name != null then (
    if c.v > 0 then (c.name = null)
    println(c.name.length())
)
```

```diagnostic
error[E0212]: Not a scope: c.name
  --> <input>:7:13
   |
 7 |     println(c.name.length())
   |             ^^^^^^^^^^^^^
```

## A loop ends the narrowing of a field it writes

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def c = C(1, "abc")
if c.name != null then (
    for i in 0..2 do (c.name = null)
    println(c.name.length())
)
```

```diagnostic
error[E0212]: Not a scope: c.name
  --> <input>:7:13
   |
 7 |     println(c.name.length())
   |             ^^^^^^^^^^^^^
```

## A `match` arm ends the narrowing of a field it writes

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def c = C(1, "abc")
if c.name != null then (
    match c.v case 1 then (c.name = null) else (0)
    println(c.name.length())
)
```

```diagnostic
error[E0212]: Not a scope: c.name
  --> <input>:7:13
   |
 7 |     println(c.name.length())
   |             ^^^^^^^^^^^^^
```

## The right side of `and` ends the narrowing of the left side

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def wipe = fn volatile (x: mut C): bool -> (x.name = null; true)
def c = C(1, "abc")
if c.name != null and wipe(c) then (println(c.name.length()))
```

```diagnostic
error[E0212]: Not a scope: c.name
  --> <input>:6:45
   |
 6 | if c.name != null and wipe(c) then (println(c.name.length()))
   |                                             ^^^^^^^^^^^^^
```

## A loop that writes something else keeps the narrowing

```babble
# skip interpreter-lean: unsupported: member length of string
def c = C(1, "abc")
if c.name != null then (
    var i = 0
    while i < 3 do (i += 1)
    println(c.name.length())
)
```

```stdout
3
```

## A class that implements `Src of int` is no `Src of string`

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Src of T = interface (def get: fn (): T)
def Impl = class () implements Src of int (def get = fn (): int -> (3))
def look = fn (x: Src of string): int -> (x.get().length())
println(look(Impl()))
```

```diagnostic
error[E0201]: Type error: expected Src(string), got Impl
  --> <input>:7:14
   |
 7 | println(look(Impl()))
   |              ^^^^^^
```

## A class that implements `Src of int` is a `Src of any`

```babble
def Src of T = interface (def get: fn (): T)
def Impl of T = class (def v: T) implements Src of T (def get = fn (): T -> (this.v))
def look = fn (x: Src of any): any -> (x.get())
println(look(Impl(3)))
```

```stdout
3
```

## A threadsafe callback cannot write to a captured variable

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def par = import("std/parallel")
def main = fn io (): void -> (
    var total = 0
    par.forEach(0..<3, fn (i) -> (total += i))
    println(total)
)
main()
```

```diagnostic
error[E0303]: Type error: expected mut io threadsafe (p0: int): any?, got (i: int): int
  --> <input>:7:24
   |
 7 |     par.forEach(0..<3, fn (i) -> (total += i))
   |                        ^^^^^^^^^^^^^^^^^^^^^^
```

## A threadsafe callback cannot read a variable that may change

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def main = fn io (): void -> (
    var total = 0
    total = 2
    run(fn (i) -> (println(total + i)))
)
main()
```

```diagnostic
error[E0303]: Type error: expected mut io threadsafe (p0: int): any?, got (i: int): null
  --> <input>:7:9
   |
 7 |     run(fn (i) -> (println(total + i)))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A threadsafe callback cannot fill a captured list

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def main = fn io (): void -> (
    def seen = list of int ()
    run(fn (i) -> (seen.add(i)))
    println(seen.size())
)
main()
```

```diagnostic
error[E0303]: Type error: expected mut io threadsafe (p0: int): any?, got (i: int): bool
  --> <input>:6:9
   |
 6 |     run(fn (i) -> (seen.add(i)))
   |         ^^^^^^^^^^^^^^^^^^^^^^^
```

## A threadsafe callback cannot call a function that writes to a captured variable

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
var total = 0
def count = fn io (i: int): void -> (total = i)
run(fn (i) -> (count(i)))
```

```diagnostic
error[E0303]: Type error: expected mut io threadsafe (p0: int): any?, got (i: int): null
  --> <input>:6:5
   |
 6 | run(fn (i) -> (count(i)))
   |     ^^^^^^^^^^^^^^^^^^^^
```

## A function declared `io` alone is no threadsafe callback

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def show = fn io (i: int): any? -> (println(i))
run(show)
```

```diagnostic
error[E0311]: Type error: expected mut io threadsafe (p0: int): any?, got io (i: int): any?
  --> <input>:5:5
   |
 5 | run(show)
   |     ^^^^
```

## A threadsafe callback cannot call a parameter that is not threadsafe

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def twice = fn io calling f (f: fn io (int): void): void -> (run(fn (i) -> (f(i))))
twice(fn (i) -> (println(i)))
```

```diagnostic
error[E0303]: Type error: expected mut io threadsafe (p0: int): any?, got (i: int): null
  --> <input>:4:66
   |
 4 | def twice = fn io calling f (f: fn io (int): void): void -> (run(fn (i) -> (f(i))))
   |                                                                  ^^^^^^^^^^^^^^^^
```

## A method that changes its object is no threadsafe callback

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Count = class (var v: int) (def set = fn mut io (i: int): any? -> (this.v = i))
def c: mut shared Count = Count(1)
run(c.set)
```

```diagnostic
error[E0311]: Type error: expected mut io threadsafe (p0: int): any?, got mut io (i: int): any?
  --> <input>:6:5
   |
 6 | run(c.set)
   |     ^^^^^
```

## A threadsafe callback may use its own variables and frozen values

```babble
# skip interpreter-lean: unsupported: 'list'
def main = fn io (): void -> (
    def names: shared list of int = list(4, 5)
    run(fn (i) -> (
        def own = list(1)
        own.add(i)
        var k = 0
        k += own.size()
        println(k + names.get(i))
    ))
)
main()
```

```stdout
7
```

## An overloaded function gives its callback the types of its parameters

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def each = overload (
    fn calling f (xs: list of int, f: fn (list of int): any?): void -> (f(xs)),
    fn calling f (s: string, f: fn (string): any?): void -> (f(s))
)
def kept = list of (list of int) ()
each(list(1), fn (x) -> (kept.add(x)))
```

```diagnostic
error[E0312]: Type error: expected mut io (p0: list(int)): any?, got (x: shared list(int)): bool
  --> <input>:9:15
   |
 9 | each(list(1), fn (x) -> (kept.add(x)))
   |               ^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot pass const borrowed value to non-borrow Java parameter
  --> <input>:9:35
   |
 9 | each(list(1), fn (x) -> (kept.add(x)))
   |                                   ^
```

## A loop over an alias of rest arguments does not store them

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def first = fn (xs: C...): shared C -> (
    def all = xs
    for x in all do (return x)
    throw exception("")
)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:6:22
   |
 6 |     for x in all do (return x)
   |                      ^^^^^^^^
```

## A loop over rest arguments marked `mut` writes to the objects of the caller

```babble
# skip interpreter-lean: unsupported: variadic parameters
def reset = fn (xs: mut C...): void -> (for x in xs do (x.v = 0))
def a = C(1, null)
reset(a)
println(a.v)
```

```stdout
0
```

## An object that another name borrows cannot move into a call

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def poke = fn io (c: mut C) -> (c.v = 2)
def a = C(1, null)
def b: mut C = a
def u = take(a)
poke(b)
println(u.v)
```

```diagnostic
error[E0306]: Cannot move: value is borrowed by b
  --> <input>:7:14
   |
 7 | def u = take(a)
   |              ^
```

## An object cannot freeze while another borrows it

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (c: C) ( def get = fn volatile () -> (c.v) )
def a = C(1, null)
def b = Box(a)
def z = freeze(a)
println(b.get() + z.v)
```

```diagnostic
error[E0306]: Cannot freeze a: value is borrowed by b
  --> <input>:7:16
   |
 7 | def z = freeze(a)
   |                ^
```

## An object that borrows cannot be stored

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (c: C) ( def get = fn volatile () -> (c.v) )
def a = C(1, null)
def l = list(Box(a))
println(l.size())
```

```diagnostic
error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:6:14
   |
 6 | def l = list(Box(a))
   |              ^^^^^^
```

## An object that only reads an argument while it is made does not borrow it

```babble
def Box = class (c: C) ( def n = c.v; def get = fn () -> (this.n) )
def a = C(1, null)
def b: shared Box = Box(a)
def u = take(a)
u.v = 4
println(b.get())
```

```stdout
1
```
