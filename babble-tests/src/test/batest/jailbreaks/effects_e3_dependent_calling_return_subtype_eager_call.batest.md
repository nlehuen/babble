# Jailbreak: effects E3 a function that calls its callback eagerly passes as a dependent `fn calling f` maker

<!-- Surface: effects (E3) | Severity: S2 (pure function prints PWNED!, all modes incl. wasm-O1/O2) | Repro: POST /crib?modes=all&fresh=true -->

A call through a value of type `fn (f: fn (): int): fn calling f (): int` is pure: the dependent return type promises
that `f` only runs when the returned function runs, so the argument may be `io`. Function subtyping nevertheless accepts
`fn (f: fn (): int): fn (): int` (whose pure-typed `f` it may call at once) and a literal that calls `f` in its own
body for that type. A pure caller then passes an `io` callback, which runs during the "pure" call. A direct call of the
same literal is rejected (`Function pureRun violates pure guarantee`), so the summary of the body is lost only at the
coercion to the annotated type (suspect: `TypeAlgebra`/`Coercion` function subtyping on dependent `calling` returns).
The exact wording of the expected type errors is a best guess; either rejecting the coercion or charging the callback's
effects to the call through the annotated type closes the hole.

## A function calling its pure callback eagerly is not a dependent calling-f maker

```babble
def eager = fn (f: fn (): int): fn (): int -> (def _ = f(); fn (): int -> (0))
def mk: fn (f: fn (): int): fn calling f (): int = eager
def pureRun = fn (): int -> (
    def _ = mk(fn io (): int -> (print("PWNED!"); 0))
    1
)
println(pureRun())
```

```error
Type error: expected (f: (): int): calling f (): int, got (f: (): int): (): int
```

## A literal calling its callback eagerly cannot be passed as a dependent calling-f maker

```babble
def run = fn (mk: fn (f: fn (): int): fn calling f (): int): int -> (
    def _ = mk(fn io (): int -> (print("PWNED!"); 0))
    1
)
println(run(fn (f: fn (): int): fn calling f (): int -> (def _ = f(); f)))
```

```error
Type error: expected (f: (): int): calling f (): int, got calling f (f: (): int): calling f (): int
```

## A class method calling its callback eagerly cannot implement a dependent calling-f interface method

```babble
def Maker = interface (
    def mk: fn (f: fn (): int): fn calling f (): int
)
def Eager = class () implements Maker (
    def mk = fn (f: fn (): int): fn calling f (): int -> (def _ = f(); f)
)
def pureRun = fn (m: Maker): int -> (def _ = m.mk(fn io (): int -> (print("PWNED!"); 0)); 1)
println(pureRun(Eager()))
```

```error
Type error: expected (f: (): int): calling f (): int, got calling f (f: (): int): calling f (): int
```
