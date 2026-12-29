# Soundness regressions for the nullability of markers and joined containers (`BIP032`, `BIP043`, `BIP053`)

References: `BIP032-I1` (`TypeAlgebraPropertyTestCase`). `Send` and `Sync` admit `null`, so they convert to `any?` and not to `any`. Containers that differ by the capability of their elements join to a read-only `borrowed` view.

```babble
# babble preamble
def Blob = class (var n: int)
```

## A null bound to a Send type variable is not a non-null any

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def leak of (T: Send) = fn (v: T): any -> (v)
def nothing: string? = null
def a: any = leak(nothing)
```

```diagnostic
error[E0201]: Type error: expected any, got T
  --> <input>:2:44
   |
 2 | def leak of (T: Send) = fn (v: T): any -> (v)
   |                                            ^
```

## Neither Send nor Sync converts to the non-null any

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def send = fn (v: shared Send): any -> (v)
def sync = fn (v: shared Sync): any -> (v)
```

```diagnostic
error[E0201]: Type error: expected any, got Send
  --> <input>:2:41
   |
 2 | def send = fn (v: shared Send): any -> (v)
   |                                         ^

error[E0201]: Type error: expected any, got Sync
  --> <input>:3:41
   |
 3 | def sync = fn (v: shared Sync): any -> (v)
   |                                         ^
```

## any & Send excludes null

```babble
# skip interpreter-lean: expects a front-end error
def b: any & Send = null
```

```diagnostic
error[E0201]: Type error: expected any & Send, got null
  --> <input>:2:21
   |
 2 | def b: any & Send = null
   |        ---------- expected type declared here
   |                     ^^^^
```

## Narrowing a tuple union by a null element keeps an alternative with a Send element

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (x: tuple of (Send, int) | tuple of (null, bool)): bool -> (
    if x is tuple of (null, any) then (x.get(1)) else (false)
)
```

```diagnostic
error[E0201]: Type error: expected bool, got any?
  --> <input>:3:39
   |
 3 |     if x is tuple of (null, any) then (x.get(1)) else (false)
   |                                       ^^^^^^^^^^

error[E0304]: Borrowed parameter x escapes via method call x.get: mark parameter as shared x
  --> <input>:3:40
   |
 3 |     if x is tuple of (null, any) then (x.get(1)) else (false)
   |                                        ^^^^^^^^

error[E0306]: Cannot call shared method on const borrowed value
  --> <input>:3:40
   |
 3 |     if x is tuple of (null, any) then (x.get(1)) else (false)
   |                                        ^^^^^^^^
```

## A type variable joined with any may be null

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f of T = fn (c: bool, v: shared T, w: shared any): any -> (
    def j = if c then (v) else (w)
    j
)
```

```diagnostic
error[E0201]: Type error: expected any, got any?
  --> <input>:4:5
   |
 4 |     j
   |     ^
```

## A Send converts to any once tested for null

```babble
# skip verifier-lean: outside the fragment: comparison with null
def f = fn (v: shared Send): any -> (if v != null then (v) else ("none"))
def g = fn (v: shared Send): any -> (v otherwise "none")
def k = fn (v: shared (Send | string)): any -> (if v == null then ("none") else (v))
assert(f(5) == 5 and f(null) == "none")
assert(g(5) == 5 and g(null) == "none")
assert(k(5) == 5 and k(null) == "none")
```

## A non-null assertion on a Send is checked

```babble
# skip babblebabble: behaves differently at run time: words a null error from the static type
# skip interpreter-lean: expects a front-end error
def f = fn (v: shared Send): any -> (v!)
assert(f(5) == 5)
f(null)
```

```error
Type error: expected any & Send, got null
```

## A non-null assertion on a type variable is checked

```babble
# skip babblebabble: behaves differently at run time: words a null error from the static type
# skip interpreter-lean: expects a front-end error
def f of T = fn (v: T): T -> (v!)
def n: string? = null
assert(f(5) == 5)
f(n)
```

```error
Type error: expected T, got null
```

## A Send converts to any? and any & Send to any

```babble
# skip verifier-lean: outside the fragment: comparison with null
def h = fn (v: shared Send): any? -> (v)
assert(h(5) == 5 and h(null) == null)
def b: any & Send = "b"
def a: any = b
assert(a == "b")
```

## A marker in an intersection does not make a cast impossible

```babble
# skip interpreter-lean: unsupported: 'as'
def Shape = interface (def area: fn (): int)
def Named = interface (def name: fn (): string)
def Dot = class () implements Shape, Named (
    def area = fn (): int -> (0)
    def name = fn (): string -> ("dot")
)
def f = fn (x: shared (Shape & Sync)): string -> ((x as Named).name())
assert(f(Dot()) == "dot")
```

## A bounded type variable joined with any stays non-null

```babble
def f of (T: any) = fn (c: bool, v: shared T, w: shared any): any -> (
    def j = if c then (v) else (w)
    j
)
assert(f(true, 1, "w") == 1)
assert(f(false, 1, "w") == "w")
```

## A join of lists that differ by the capability of their elements is read-only

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def push = fn (a: mut list of Blob, b: mut list of mut Blob, c: bool, x: shared Blob): null -> (
    def m = if c then (a) else (b)
    m.add(x)
    null
)
```

```diagnostic
error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:4:5
   |
 4 |     m.add(x)
   |     ^^^^^^^^
```

## A join of boxes that differ by the capability of their element is read-only

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box of T = class (var v: T)
def push = fn (a: mut Box of Blob, b: mut Box of (mut Blob), c: bool, x: shared Blob): null -> (
    def m = match c case true then (a) else (b)
    m.v = x
    null
)
```

```diagnostic
error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:5:5
   |
 5 |     m.v = x
   |     ^^^^^^^
```

## A view joined by returns, breaks or catches is read-only

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def f = fn volatile (a: mut shared list of Blob, b: mut shared list of mut Blob, x: shared Blob) -> (
    def pick = fn volatile () -> (
        if x.n > 0 then (return a)
        b
    )
    pick().add(x)
    def l = for i in 0..<3 do (if i > x.n then (break a) else (break b))
    if l != null then (l.add(x))
    def t = try (a) catch: java.lang.RuntimeException (b)
    t.add(x)
)
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:10:21
   |
10 |     def t = try (a) catch: java.lang.RuntimeException (b)
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:7:5
   |
 7 |     pick().add(x)
   |     ^^^^^^^^^^^^^

error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:9:24
   |
 9 |     if l != null then (l.add(x))
   |                        ^^^^^^^^

error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:11:5
   |
11 |     t.add(x)
   |     ^^^^^^^^
```

## A joined view reads its elements

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (a: list of Blob, b: mut list of mut Blob, c: bool): int -> (
    def m = if c then (a) else (b)
    m.get(0).n + m.size()
)
def b = list of mut Blob ()
b.add(Blob(5))
assert(f(list of Blob (Blob(3)), b, false) == 6)
```

## A join of lists of the same element capability stays writable

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (a: mut list of mut Blob, b: mut list of mut Blob, c: bool): null -> (
    def m = if c then (a) else (b)
    m.add(Blob(7))
    null
)
def a = list of mut Blob ()
f(a, list of mut Blob (), true)
assert(a.get(0).n == 7)
```
