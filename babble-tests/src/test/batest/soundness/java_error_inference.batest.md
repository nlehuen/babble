# Soundness regressions: bytecode-inferred `throwsJavaError` on Java calls (`BIP054-D2`)

A Java call may throw a `java.lang.Error`, which `catch (e: exception)` and an untyped `catch` do not intercept (`BIP028`), when its bytecode reaches a `throw` of an `Error`, open (interface, abstract or overridable) dispatch, or a native method without a curated axiom. `JavaErrorAnalyzer` infers this from bytecode instead of a hardcoded list of JDK classes: a `try` around such a call is not `nothrow`, while a call whose bytecode throws only `Exception`s still is.

```skip
babblebabble: uses Java classes
interpreter-lean: stuck: No such name: java; expects a front-end error
```

## Arrays.sort calling a Babble compareTo that throws Error is not nothrow

```babble
def Bad = class () implements java.lang.Comparable of Bad (
    def compareTo = fn (o: Bad): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (xs: array of Bad): int -> (
    try (java.util.Arrays.sort(xs); 0) catch e (1)
)
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:9
   |
 4 | | def f = fn nothrow (xs: array of Bad): int -> (
 5 | |     try (java.util.Arrays.sort(xs); 0) catch e (1)
 6 | | )
   | |^

error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:4:9
   |
 4 | | def f = fn nothrow (xs: array of Bad): int -> (
 5 | |     try (java.util.Arrays.sort(xs); 0) catch e (1)
 6 | | )
   | |^
 5 |     try (java.util.Arrays.sort(xs); 0) catch e (1)
   |          ------------------------- call to 'sort' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'sort' is not nothrow

error[E0304]: Borrowed parameter xs escapes via Java call argument: mark parameter as shared xs
  --> <input>:5:32
   |
 5 |     try (java.util.Arrays.sort(xs); 0) catch e (1)
   |                                ^^

error[E0306]: Cannot pass const borrowed value to mut shared parameter
  --> <input>:5:32
   |
 5 |     try (java.util.Arrays.sort(xs); 0) catch e (1)
   |                                ^^
```

## HashMap.put calling a Babble hashCode that throws Error is not nothrow

```babble
def Key = class () (
    def hashCode = fn (): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (
    def m = java.util.HashMap of (Key, int) ()
    try (m.put(Key(), 1); 0) catch e (1)
)
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:4:9
   |
 4 | | def f = fn nothrow (): int -> (
 5 | |     def m = java.util.HashMap of (Key, int) ()
 6 | |     try (m.put(Key(), 1); 0) catch e (1)
 7 | | )
   | |^
 5 |     def m = java.util.HashMap of (Key, int) ()
   |             ---------------------------------- call to 'HashMap' may throw
 6 |     try (m.put(Key(), 1); 0) catch e (1)
   |          --------------- call to 'put' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'HashMap' is not nothrow
   = note: call to 'put' is not nothrow
```

## String.valueOf calling a Babble toString that throws Error is not nothrow

```babble
def Evil = class () (
    def toString = fn (): string -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): string -> (
    try (java.lang.String.valueOf(Evil())) catch e ("caught")
)
```

```diagnostic
error[E0302]: Function f violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:4:9
   |
 4 | | def f = fn nothrow (): string -> (
 5 | |     try (java.lang.String.valueOf(Evil())) catch e ("caught")
 6 | | )
   | |^

error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:4:9
   |
 4 | | def f = fn nothrow (): string -> (
 5 | |     try (java.lang.String.valueOf(Evil())) catch e ("caught")
 6 | | )
   | |^
 5 |     try (java.lang.String.valueOf(Evil())) catch e ("caught")
   |          -------------------------------- call to 'valueOf' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'valueOf' is not nothrow
```

## Optional.map calling a Babble function that throws Error is not nothrow

```babble
def f = fn nothrow (g: fn (x: int): int): int -> (
    try (java.util.Optional.of(1).map(g); 0) catch e (1)
)
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:9
   |
 1 | | def f = fn nothrow (g: fn (x: int): int): int -> (
 2 | |     try (java.util.Optional.of(1).map(g); 0) catch e (1)
 3 | | )
   | |^

error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | | def f = fn nothrow (g: fn (x: int): int): int -> (
 2 | |     try (java.util.Optional.of(1).map(g); 0) catch e (1)
 3 | | )
   | |^
 2 |     try (java.util.Optional.of(1).map(g); 0) catch e (1)
   |          ------------------------ call to 'of' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'of' is not nothrow

error[E0304]: Borrowed parameter g escapes via Java call argument: mark parameter as shared g
  --> <input>:2:39
   |
 2 |     try (java.util.Optional.of(1).map(g); 0) catch e (1)
   |                                       ^

error[E0306]: Cannot pass const borrowed value to non-borrow Java parameter
  --> <input>:2:39
   |
 2 |     try (java.util.Optional.of(1).map(g); 0) catch e (1)
   |                                       ^
```

## Untyped catch around Math.floorDiv, which throws only ArithmeticException, is nothrow

```babble
# skip wasm: not portable: java.*
def f = fn nothrow (a: int, b: int): int -> (
    try (java.lang.Math.floorDiv(a, b)) catch (-1)
)
assert(f(7, 2) == 3 and f(-7, 2) == -4 and f(1, 0) == -1)
```

## Untyped catch around Objects.requireNonNull, which throws only NullPointerException, is nothrow

```babble
# skip wasm: not portable: java.*
def f = fn nothrow (x: string?): string -> (
    try (java.util.Objects.requireNonNull(x) as string) catch ("null")
)
assert(f("a") == "a" and f(null) == "null")
```

## Untyped catch around Integer.parseInt is nothrow: its JDK digit lookup is curated Error-free

Bytecode inference already makes `parseInt` and `append` `io` on their own, so these two cases
declare `io` and pin only the `Error` bit.

```babble
# skip wasm: not portable: java.*
def parse = fn io nothrow (s: string): int? -> (try (java.lang.Integer.parseInt(s)) catch (null))
assert(parse("12") == 12 and parse("x") == null)
```

## Untyped catch around String.substring is nothrow: its bounds-check formatter is curated Error-free

```babble
# skip wasm: not portable: java.*
def sub = fn nothrow (s: string): string? -> (
    try (java.lang.String(s).substring(1)) catch (null)
)
assert(sub("ab") == "b" and sub("") == null)
```

## Untyped catch around StringBuilder.append is nothrow: it reaches the same bounds check

```babble
# skip wasm: not portable: java.*
def app = fn io nothrow (s: string): string -> (
    try (java.lang.StringBuilder().append(s).toString()) catch ("")
)
assert(app("ab") == "ab")
```

## A subclass of an open Java class may throw an Error that the class itself does not

```babble
def f = fn io nothrow (t: mut shared java.util.StringTokenizer): int -> (
    try (t.countTokens()) catch (-1)
)
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | | def f = fn io nothrow (t: mut shared java.util.StringTokenizer): int -> (
 2 | |     try (t.countTokens()) catch (-1)
 3 | | )
   | |^
 2 |     try (t.countTokens()) catch (-1)
   |          --------------- call to 'countTokens' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'countTokens' is not nothrow
```

## An open Java class built in the same function throws only what its own body throws

```babble
# skip wasm: not portable: java.*
def f = fn nothrow (s: string): string -> (
    try (java.util.StringTokenizer(s).nextToken()) catch ("none")
)
assert(f("a b") == "a" and f("") == "none")
```
