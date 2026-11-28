# Jailbreak : types T6 closure in a field initializer reads a later, uninitialized field
<!-- Surface: types (T6) | Severity: S1 (S0 parity divergence) | Repro: POST /crib?modes=all&fresh=true | Observed : 3-way divergence : interpret fails at runtime with "Member used before definition : b", O0/O1/O2 print "true" (null stored in a non-null string field), wasm-O1/wasm-O2 print "false" -->

A direct `this.b` read in an earlier field initializer is rejected statically (`Member used before definition : b`), and an `init` block reading `this` in a closure is rejected (`Cannot use this before all fields are initialized`). A closure literal capturing `this` inside a field initializer is not checked : calling it immediately (or through a helper) reads the uninitialized field.

## Immediately called closure in field initializer must not read a later field

```babble
def C = class () (
    def a: string = (fn (): string -> (this.b))()
    def b: string = "x"
)
println(C().a == null)
```

```error
before
```

## Closure passed to a helper in field initializer must not read a later field

```babble
def call = fn (f: fn (): string): string -> (f())
def C = class () (
    def a: string = call(fn (): string -> (this.b))
    def b: string = "x"
)
println(C().a == null)
```

```error
before
```
