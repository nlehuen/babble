# Postfix non-null assertion (e!): narrowing T? to T, runtime null checks, and effect checking

References: BIP011 (§6.1 non-null assertion), BIP008 (nullables), BIP016 (nothrow)

```skip
interpreter-lean: expects a front-end error; unsupported: non-null assertion '!'
```

## Case 1

```babble
def s: string? = "hello"
def n: int? = 41
assert(s! + "!" == "hello!")
assert(n! + 1 == 42)
```

## Error: Type error: expected string, got null

```babble
# skip babblebabble: behaves differently at run time: words a null error from the static type
def s: string? = null
s!
```

```error
Type error: expected string, got null
```

## Compile-time error: null literal cannot be asserted non-null

```babble
def x = null!
```

```diagnostic
error[E0201]: Type error: expected any, got null
  --> <input>:1:9
   |
 1 | def x = null!
   |         ^^^^
```

## Non-null assertion can throw at runtime and therefore violates nothrow

```babble
def f = fn nothrow (s: string?): string -> (
    s!
)
assert(f("ok") == "ok")
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | | def f = fn nothrow (s: string?): string -> (
 2 | |     s!
 3 | | )
   | |^
 2 |     s!
   |     -- non-null assertion '!' may throw
   |
   = help: check for null with 'if x != null' or use 'otherwise' instead of '!'
   = note: non-null assertion '!' throws if value is null
```

## Redundant non-null assertion on a non-nullable value warns and evaluates to the value

```babble
def n: int = 42
assert(n! == 42)
```

```diagnostic
warning[W0004]: Redundant non-null assertion: int
  --> <input>:2:8
   |
 2 | assert(n! == 42)
   |        ^^
```
