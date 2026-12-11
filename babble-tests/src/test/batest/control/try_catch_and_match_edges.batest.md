# Try-catch-finally scope and match range-test codegen edge cases

Covers `TryCatchEmitter` nominal reference return through `finally`, empty `finally`, typed-catch fallthrough, namespace-scoped `try`/`catch`, and `MatchEmitter` range tests with `try` bounds and `step` at `-O0`.

## Reference return through finally and empty finally block

```babble
var ticks = 0
def retRef = fn io (flag: bool): string -> (
    try (if flag then (return "early") else ("ok")) finally (ticks += 1)
)
def emptyFin = fn (x: int): int -> (try (x + 1) finally ())
assert(retRef(true) == "early" and retRef(false) == "ok" and ticks == 2 and emptyFin(4) == 5)
```

## Typed Babble exception catch fallthrough to untyped catch

```babble
;; skip interpreter-lean: stuck: Type error: cannot throw object
def E1 = class () ()
def E2 = class () ()
def run = fn (which: int): int -> (
    try (if which == 1 then (throw E1()) else (throw E2()))
    catch _: E1 then (10)
    catch _ then (20)
)
assert(run(1) == 10 and run(2) == 20)
```

## Match range test with try-containing bounds and explicit step

```babble
;; skip interpreter-lean: unsupported: 'match'
def may = fn (f: bool, v: int): int -> (if f then (throw exception("e")) else (v))
def f = fn (x: int?, fl: bool): int -> (
    def r1 = match x case (try (may(fl, 1)) catch _ then (0))..(try (may(fl, 5)) catch _ then (2)) then (1) else (0)
    def r2 = match x case (1..9).step(2) then (2) else (0)
    r1 + r2
)
assert(f(3, false) == 3 and f(2, false) == 1)
```

## Match range test with try-containing lower bound and explicit step

```babble
;; skip interpreter-lean: unsupported: 'match'
def may = fn (f: bool, v: int): int -> (if f then (throw exception("e")) else (v))
def f = fn (x: int?, fl: bool): int -> (
    match x case ((try (may(fl, 1)) catch _ then (0))..9).step(2) then (1) else (0)
)
assert(f(3, false) == 1 and f(2, false) == 0)
```

## Array sequence destructuring in match

```babble
;; skip interpreter-lean: unsupported: 'match'
def f = fn (xs: any): int -> (
    match xs
        case is array(def a: int, def b: int) then (a + b)
        else (0)
)
assert(f((array of int).of(4, 5)) == 9 and f(list(4, 5)) == 0)
```

## Namespace-scoped try and catch bodies inside a method

```babble
def Host = class () (
    def run = fn (fail: bool): int -> (
        try (
            def C = class (def v: int) ()
            if fail then (throw exception("boom")) else (C(7).v)
        ) catch _ then (
            def D = class (def v: int) ()
            D(9).v
        )
    )
)
assert(Host().run(false) == 7 and Host().run(true) == 9)
```
