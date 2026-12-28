# Multi-Span `E0307` Explainability Diagnostics and `nothrow` Restoration

References: `BIP096-I3`, `BIP096-D11`, `BIP062`, `ThrowSite`, `EffectChecker`, `effect_checker.ba`.

## Function nothrow violation from division by zero and bounds check

```babble
# skip interpreter-lean: expects a front-end error
def badDivAndBounds = fn nothrow (a: array of int, i: int, d: int): int -> (
    def v = a.at(i)
    v // d
)
```

```diagnostic
error[E0307]: Function badDivAndBounds declared nothrow violates nothrow guarantee
  --> <input>:1:23
   |
 1 | | def badDivAndBounds = fn nothrow (a: array of int, i: int, d: int): int -> (
 2 | |     def v = a.at(i)
 3 | |     v // d
 4 | | )
   | |^
 2 |     def v = a.at(i)
   |             ------- index may be out of bounds
 3 |     v // d
   |     ------ may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or 'if x != 0', or iterate 'for i in 0..<xs.size()'
   = note: 'a.at' may throw IndexOutOfBoundsException (index not proven in bounds)
   = note: integer division may divide by zero (divisor 'd' is not proven non-zero)
```

## Function nothrow violation from callee and opaque callback

```babble
# skip interpreter-lean: expects a front-end error
def mayFail = fn (n: int): int -> (100 // n)
def badCalls = fn nothrow (n: int, cb: fn (): int): int -> (
    mayFail(n) + cb()
)
```

```diagnostic
error[E0307]: Function badCalls declared nothrow violates nothrow guarantee
  --> <input>:2:16
   |
 2 | | def badCalls = fn nothrow (n: int, cb: fn (): int): int -> (
 3 | |     mayFail(n) + cb()
 4 | | )
   | |^
 3 |     mayFail(n) + cb()
   |     ---------- call to 'mayFail' may throw
   |                  ---- callback 'cb' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'mayFail' is not nothrow
   = note: callback 'cb' is not declared nothrow
```

## Function nothrow violation from explicit throw, cast, and non-null assertion

```babble
# skip interpreter-lean: expects a front-end error
def badOps = fn nothrow (flag: bool, x: any, s: string?): int -> (
    if flag then (throw exception("boom"))
    (x as int) + s!.length()
)
```

```diagnostic
error[E0307]: Function badOps declared nothrow violates nothrow guarantee
  --> <input>:1:14
   |
 1 | | def badOps = fn nothrow (flag: bool, x: any, s: string?): int -> (
 2 | |     if flag then (throw exception("boom"))
 3 | |     (x as int) + s!.length()
 4 | | )
   | |^
 2 |     if flag then (throw exception("boom"))
   |                   ----------------------- explicit throw
 3 |     (x as int) + s!.length()
   |      -------- cast 'as' may throw
   |                  -- non-null assertion '!' may throw
   |
   = help: check for null with 'if x != null' or use 'otherwise' instead of '!'
   = note: explicit 'throw' is not caught locally
   = note: runtime cast 'as' throws if value does not match target type
   = note: non-null assertion '!' throws if value is null
```

## Constructor init nothrow violation reports secondary span and note

```babble
# skip interpreter-lean: expects a front-end error
def BadInit = class (d: int) (
    def q: int
    init nothrow (
        this.q = 10 // d
    )
)
```

```diagnostic
error[E0307]: Constructor declared nothrow violates nothrow guarantee
  --> <input>:3:5
   |
 3 | |     init nothrow (
 4 | |         this.q = 10 // d
 5 | |     )
   | |^
 4 |         this.q = 10 // d
   |                  ------- may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or guard with 'if x != 0'
   = note: integer division may divide by zero (divisor 'd' is not proven non-zero)
```

## Exhaustive catch restores nothrow on pure try/catch wrapper

```babble
# skip interpreter-lean: unsupported: int(string)
def parseInt = fn (s: string): int -> (int(s))
def safeWrap = fn nothrow (s: string): int -> (
    try (parseInt(s)) catch (0)
)
assert(safeWrap("42") == 42 and safeWrap("bad") == 0)
```

## Non-exhaustive typed catch leaves E0307 diagnostic with callee note

```babble
# skip interpreter-lean: expects a front-end error
def MyErr = record (msg: string)
def parseInt = fn (s: string): int -> (int(s))
def badWrap = fn nothrow (s: string): int -> (
    try (parseInt(s)) catch _: MyErr (0)
)
```

```diagnostic
error[E0307]: Function badWrap declared nothrow violates nothrow guarantee
  --> <input>:3:15
   |
 3 | | def badWrap = fn nothrow (s: string): int -> (
 4 | |     try (parseInt(s)) catch _: MyErr (0)
 5 | | )
   | |^
 4 |     try (parseInt(s)) catch _: MyErr (0)
   |          ----------- call to 'parseInt' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'parseInt' is not nothrow
```
