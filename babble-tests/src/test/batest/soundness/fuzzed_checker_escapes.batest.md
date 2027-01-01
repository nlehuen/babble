# Laundering attacks found by the soak

References: `BIP032` (`BIP032-I3`, `BIP032-I4`), `BIP099-D5`, `BIP053-D11`.

Each program is the minimized form of a generated one (`-Pescape`) that the checker used to accept.

```babble
# babble preamble
def C = class (var v: int, var name: string?)
def take = fn (c: mut unique C): mut unique C -> (c)
```

## An exception keeps the write to a narrowed field

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def c = C(1, "abc")
if c.name != null then (
    try (c.name = null; throw exception("e")) catch (0)
    println(c.name.length())
)
```

```diagnostic
error[E0212]: Not a scope: c.name
  --> <input>:6:13
   |
 6 |     println(c.name.length())
   |             ^^^^^^^^^^^^^
```

## A `finally` block sees the writes of the `catch` block

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def c = C(1, "abc")
if c.name != null then (
    try (throw exception("e")) catch (c.name = null) finally (println(c.name.length()))
)
```

```diagnostic
error[E0212]: Not a scope: c.name
  --> <input>:5:71
   |
 5 |     try (throw exception("e")) catch (c.name = null) finally (println(c.name.length()))
   |                                                                       ^^^^^^^^^^^^^
```

## A callback writes to a narrowed field

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def run = fn calling f (f: fn mut (): int): int -> (f())
def c = C(1, "abc")
if c.name != null then (
    def n = run(fn () -> (c.name = null; 0))
    println(n, " ", c.name.length())
)
```

```diagnostic
error[E0212]: Not a scope: c.name
  --> <input>:7:21
   |
 7 |     println(n, " ", c.name.length())
   |                     ^^^^^^^^^^^^^
```

## A callback that writes nothing keeps the narrowing

```babble
# skip interpreter-lean: unsupported: member length of string
def run = fn calling f (f: fn (): int): int -> (f())
def c = C(1, "abc")
if c.name != null then (
    def n = run(fn () -> (2))
    println(n, " ", c.name.length())
)
```

```stdout
2 3
```

## A writable field of a generic record stays writable

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def R of T = record (v: mut T)
def a = C(1, null)
def b: shared C = R(a).v
a.v = 2
println(b.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local b)
  --> <input>:5:1
   |
 5 | def b: shared C = R(a).v
   | ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Rest arguments are lent, not given

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def K = class (c: shared C)
def give = fn (xs: C...): shared C -> (for x in xs do (return x); throw exception(""))
def keep = fn (xs: C...): K -> (for x in xs do (return K(x)); throw exception(""))
def lend = fn (xs: mut C...): mut shared C -> (for x in xs do (return x); throw exception(""))
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:4:56
   |
 4 | def give = fn (xs: C...): shared C -> (for x in xs do (return x); throw exception(""))
   |                                                        ^^^^^^^^

error[E0304]: Borrowed parameter xs escapes via call to K: mark parameter as shared xs
  --> <input>:5:58
   |
 5 | def keep = fn (xs: C...): K -> (for x in xs do (return K(x)); throw exception(""))
   |                                                          ^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:5:58
   |
 5 | def keep = fn (xs: C...): K -> (for x in xs do (return K(x)); throw exception(""))
   |                                                          ^

error[E0306]: Cannot transfer mut borrowed to mut shared (return)
  --> <input>:6:64
   |
 6 | def lend = fn (xs: mut C...): mut shared C -> (for x in xs do (return x); throw exception(""))
   |                                                                ^^^^^^^^
```

## Rest arguments marked `shared` may be kept

```babble
# skip interpreter-lean: unsupported: variadic parameters
def give = fn (xs: shared C...): shared C -> (for x in xs do (return x); throw exception(""))
println(give(C(7, null)).v)
```

```stdout
7
```

## A closure that returns a captured object aliases it

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def Keep = class (c: mut C)
def main = fn io (): void -> (
    def a = C(1, null)
    def b = Keep((fn () -> (a))())
    def u = take(move(a))
    u.v = 2
    println(b != null)
)
main()
```

```diagnostic
error[E0312]: Cannot move a: variable is not unique (reaches a shared mutable value)
  --> <input>:7:23
   |
 7 |     def u = take(move(a))
   |                       ^

error[E0234]: Impossible null comparison: non-nullable Keep cannot be null (always true for '!=')
  --> <input>:9:13
   |
 9 |     println(b != null)
   |             ^^^^^^^^^ 'Keep' is non-nullable
```

## A closure at the top level uses the borrow it names

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def poke = fn io (c: mut C) -> (c.v = 2)
def a = C(1, null)
def b: mut C = a
def u = take(a)
poke((fn () -> (b))())
println(u.v)
```

```diagnostic
error[E0306]: Cannot move: value is borrowed by b
  --> <input>:6:14
   |
 6 | def u = take(a)
   |              ^
```

## An object borrows the constructor arguments its methods name

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (c: C) ( def get = fn volatile () -> (c.v) )
def a = C(1, null)
def b = Box(a)
println(b.get())
def u = take(a)
u.v = 5
println(b.get())
```

```diagnostic
error[E0306]: Cannot move: value is borrowed by b
  --> <input>:7:14
   |
 7 | def u = take(a)
   |              ^
```

## An object with a borrowed constructor argument is not immutable

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (c: list of int) ( def size = fn volatile () -> (c.size()) )
def Keep = class (b: shared Box) ( def size = fn volatile () -> (b.size()) )
def xs = list(1)
def k = Keep(Box(xs))
xs.add(2)
println(k.size())
```

```diagnostic
error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:6:14
   |
 6 | def k = Keep(Box(xs))
   |              ^^^^^^^
```

## An object can be used until its constructor argument moves

```babble
def Box = class (c: C) ( def get = fn volatile () -> (c.v) )
def a = C(1, null)
def b = Box(a)
println(b.get())
def u = take(a)
u.v = 5
println(u.v)
```

```stdout
1
5
```
