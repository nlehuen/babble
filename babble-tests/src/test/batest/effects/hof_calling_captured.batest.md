# Higher-order calling clauses naming callbacks captured from an enclosing function (compose, currying, escap...

References: BIP017 (BIP017-D5, BIP017-D6), BIP016 (BIP016-D10)

```babble
# babble module=combinators.ba
export def compose of (A, B, C) = fn (f: fn (A): B, g: fn (B): C): fn calling (f, g) (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
```

```babble
# babble preamble
def compose of (A, B, C) = fn (f: fn (A): B, g: fn (B): C): fn calling (f, g) (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))

def inc = fn (x: int): int -> (x + 1)
def dbl = fn (x: int): int -> (x * 2)
def ioId = fn io (x: int): int -> (println("in " + x); x)

def Holder = class () (
    var cb: (fn (x: int): int)? = null
    def put = fn mut (f: shared fn (x: int): int) -> (this.cb = f)
)
```

## Case 1

```babble
def show: fn (x: int): string = compose(inc, fn (x: int): string -> ("v" + x))
def p = fn (x: int): string -> (show(x))
assert(p(41) == "v42")
```

## Case 2

```babble
def loud: fn io (x: int): int = compose(fn io (x: int): int -> (println("in " + x); x + 1), dbl)
assert(loud(3) == 8)
```

```stdout
in 3
```

## Error: Type error: expected (x: int): int, got io (p0: int): int

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad: fn (x: int): int = compose(ioId, dbl)
```

```diagnostic
error[E0311]: Type error: expected (x: int): int, got io (p0: int): int
  --> <input>:11:29
   |
11 | def bad: fn (x: int): int = compose(ioId, dbl)
   |                             ^^^^^^^^^^^^^^^^^^
```

## Error: Function p violates pure guarantee (performs I/O or external mutation...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p = fn (x: int): int -> (compose(ioId, inc)(x))
```

```diagnostic
error[E0301]: Function p violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:11:9
   |
11 | def p = fn (x: int): int -> (compose(ioId, inc)(x))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Inferred result type: the closure's own summary takes f and g as pure, yet io still reaches p

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def composeInf = fn (f: fn (int): int, g: fn (int): int) -> (fn calling (f, g) (a: int): int -> (g(f(a))))
def p = fn (x: int): int -> (composeInf(ioId, inc)(x))
```

```diagnostic
error[E0301]: Function p violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:9
   |
12 | def p = fn (x: int): int -> (composeInf(ioId, inc)(x))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A closure forwarding captured callbacks is not a subtype of a plain function type

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badCompose of (A, B, C) = fn (f: fn (A): B, g: fn (B): C): fn (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
```

```diagnostic
error[E0201]: Type error: expected (p0: A): C, got calling (f, g) (a: A): C
  --> <input>:11:78
   |
11 | def badCompose of (A, B, C) = fn (f: fn (A): B, g: fn (B): C): fn (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
   |                                                                              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Parameter in calling clause must be a function: n

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def k = fn (f: fn (int): int, n: int): fn calling (f, n) (int): int -> (fn calling (f, n) (a: int): int -> (f(a) + n))
```

```diagnostic
error[E0201]: Parameter in calling clause must be a function: n
  --> <input>:11:43
   |
11 | def k = fn (f: fn (int): int, n: int): fn calling (f, n) (int): int -> (fn calling (f, n) (a: int): int -> (f(a) + n))
   |                                           ^^^^^^^^^^^^^^

error[E0201]: Parameter in calling clause must be a function: n
  --> <input>:11:76
   |
11 | def k = fn (f: fn (int): int, n: int): fn calling (f, n) (int): int -> (fn calling (f, n) (a: int): int -> (f(a) + n))
   |                                                                            ^^^^^^^^^^^^^^
```

## A parameter type cannot name a sibling parameter in its calling clause

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def k = fn (f: fn (int): int, h: fn calling f (int): int): int -> (h(f(1)))
```

```diagnostic
error[E0220]: Unknown parameter in calling clause: f
  --> <input>:11:37
   |
11 | def k = fn (f: fn (int): int, h: fn calling f (int): int): int -> (h(f(1)))
   |                                     ^^^^^^^^^
```

## Currying: captured callbacks of nested function types are instantiated one call at a time (pure)

```babble
def curry = fn (f: fn (int): int): fn (g: fn (int): int): fn calling (f, g) (int): int -> (
    fn (g: fn (int): int): fn calling (f, g) (int): int -> (fn calling (f, g) (a: int): int -> (g(f(a))))
)
def p = fn (x: int): int -> (curry(inc)(fn (y: int): int -> (y * 10))(x))
assert(p(1) == 20)
```

## Currying: captured callbacks of nested function types are instantiated one call at a time (io)

```babble
def curry = fn (f: fn (int): int): fn (g: fn (int): int): fn calling (f, g) (int): int -> (
    fn (g: fn (int): int): fn calling (f, g) (int): int -> (fn calling (f, g) (a: int): int -> (g(f(a))))
)
def loud: fn io (x: int): int = curry(ioId)(fn (y: int): int -> (y))
assert(loud(7) == 7)
```

```stdout
in 7
```

## Calling a forwarding closure inside the capturing function inherits the callbacks' declared effects (pure)

```babble
def ok = fn (f: fn (int): int): int -> (
    def h = fn calling f (a: int): int -> (f(a) + 1)
    h(1)
)
assert(ok(fn (x: int): int -> (x * 5)) == 6)
```

## Calling a forwarding closure inside the capturing function inherits the callbacks' declared effects (io rej...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (f: fn io (int): int): int -> (
    def h = fn calling f (a: int): int -> (f(a) + 1)
    h(1)
)
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:11:11
   |
11 | | def bad = fn (f: fn io (int): int): int -> (
12 | |     def h = fn calling f (a: int): int -> (f(a) + 1)
13 | |     h(1)
14 | | )
   | |^
```

## Case 13

```babble
# skip interpreter-lean: virtual modules
def combinators = import("combinators.ba")
def show = fn (x: int): string -> (combinators.compose(inc, fn (y: int): string -> ("v" + y))(x))
assert(show(41) == "v42")
def loud: fn io (x: int): int = combinators.compose(ioId, inc)
assert(loud(1) == 2)
```

```stdout
in 1
```

## Error: Function p violates pure guarantee (performs I/O or external mutation... (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: virtual modules
def combinators = import("combinators.ba")
def p = fn (x: int): int -> (combinators.compose(ioId, inc)(x))
```

```diagnostic
error[E0301]: Function p violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:9
   |
12 | def p = fn (x: int): int -> (combinators.compose(ioId, inc)(x))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Across session inputs (compose comes from preamble input 0)

```babble
# babble session
# skip wasm, interpreter-babble-wasm-o2: session case (no Wasm REPL)
# skip interpreter-lean: session
def loud: fn io (x: int): int = compose(ioId, fn (y: int): int -> (y * 3))
```

```babble
# babble session
assert(loud(2) == 6)
```

```stdout
in 2
```

## A shared callback cannot be named in a returned calling clause, since it may be stored anywhere

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def composeShared of (A, B, C) = fn (f: shared fn (A): B, g: shared fn (B): C): fn calling (f, g) (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
assert(composeShared(inc, fn (x: int): string -> ("v" + x))(41) == "v42")
```

```diagnostic
error[E0306]: Parameter in calling clause must be borrowed: f
  --> <input>:11:84
   |
11 | def composeShared of (A, B, C) = fn (f: shared fn (A): B, g: shared fn (B): C): fn calling (f, g) (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
   |                                                                                    ^^^^^^^^^^^^^^

error[E0306]: Parameter in calling clause must be borrowed: g
  --> <input>:11:84
   |
11 | def composeShared of (A, B, C) = fn (f: shared fn (A): B, g: shared fn (B): C): fn calling (f, g) (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
   |                                                                                    ^^^^^^^^^^^^^^

error[E0306]: Parameter in calling clause must be borrowed: f
  --> <input>:11:113
   |
11 | def composeShared of (A, B, C) = fn (f: shared fn (A): B, g: shared fn (B): C): fn calling (f, g) (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
   |                                                                                                                 ^^^^^^^^^^^^^^

error[E0306]: Parameter in calling clause must be borrowed: g
  --> <input>:11:113
   |
11 | def composeShared of (A, B, C) = fn (f: shared fn (A): B, g: shared fn (B): C): fn calling (f, g) (A): C -> (fn calling (f, g) (a: A) -> (g(f(a))))
   |                                                                                                                 ^^^^^^^^^^^^^^
```

## A calling callback may be passed to compose, whose result aliases it (BIP017-D6) and is only called

```babble
def twice = fn calling f (f: fn (x: int): int, x: int): int -> (compose(f, f)(x))
def p = fn (x: int): int -> (twice(fn (y: int): int -> (y * 3), x))
assert(p(2) == 18)
```

## Error: Function p violates pure guarantee (performs I/O or external mutation... (3)

```babble
# skip interpreter-lean: expects a front-end error
def twice = fn calling f (f: fn (x: int): int, x: int): int -> (compose(f, f)(x))
def p = fn (x: int): int -> (twice(ioId, x))
```

```diagnostic
error[E0301]: Function p violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:9
   |
12 | def p = fn (x: int): int -> (twice(ioId, x))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Returning the composition of a calling callback lets it escape by return

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def both = fn calling f (f: fn (x: int): int): fn (x: int): int -> (compose(f, f))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:11:68
   |
11 | def both = fn calling f (f: fn (x: int): int): fn (x: int): int -> (compose(f, f))
   |                                                                    ^^^^^^^^^^^^^^^
```

## Error: Parameter in calling clause escapes via return: remove f from calling

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def back = fn (f: fn (x: int): int): fn calling f (x: int): fn (y: int): int -> (fn calling f (x: int) -> (f))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:11:107
   |
11 | def back = fn (f: fn (x: int): int): fn calling f (x: int): fn (y: int): int -> (fn calling f (x: int) -> (f))
   |                                                                                                           ^^^
```

## Error: Parameter in calling clause escapes via call to h.put: remove f from...

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def keep = fn (h: mut Holder, f: fn (x: int): int): fn io calling f (x: int): int -> (fn io calling f (x: int): int -> (h.put(f); f(x)))
```

```diagnostic
error[E0304]: Parameter in calling clause escapes via call to h.put: remove f from calling and mark it as shared
  --> <input>:11:127
   |
11 | def keep = fn (h: mut Holder, f: fn (x: int): int): fn io calling f (x: int): int -> (fn io calling f (x: int): int -> (h.put(f); f(x)))
   |                                                                                                                               ^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:11:127
   |
11 | def keep = fn (h: mut Holder, f: fn (x: int): int): fn io calling f (x: int): int -> (fn io calling f (x: int): int -> (h.put(f); f(x)))
   |                                                                                                                               ^
```

## A closure capturing a borrowed parameter may be returned (BIP017-D6)

```babble
def wrap = fn (f: fn (x: int): int): fn (x: int): int -> (fn (x: int): int -> (f(x) + 1))
assert(wrap(dbl)(20) == 41)
```

## A closure capturing a borrowed parameter may not be stored in a field

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def wrap = fn (f: fn (x: int): int): fn (x: int): int -> (fn (x: int): int -> (f(x) + 1))
def stash = fn (h: mut Holder, f: fn (x: int): int) -> (h.put(wrap(f)))
```

```diagnostic
error[E0304]: Borrowed parameter f escapes via call to h.put: mark parameter as shared f
  --> <input>:12:63
   |
12 | def stash = fn (h: mut Holder, f: fn (x: int): int) -> (h.put(wrap(f)))
   |                                                               ^^^^^^^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:12:63
   |
12 | def stash = fn (h: mut Holder, f: fn (x: int): int) -> (h.put(wrap(f)))
   |                                                               ^^^^^^^
   |
   = help: 'wrap' returns a const borrowed value, which cannot be stored; if it returns a new or shared value, write ': shared ...' as its return type
```
