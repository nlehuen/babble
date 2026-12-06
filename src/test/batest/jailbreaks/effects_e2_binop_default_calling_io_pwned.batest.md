# Jailbreak: effects E2 binary operator with omitted optional calling f smuggles print("PWNED!")

<!-- Surface: effects (E2) | Severity: S0/S2 (io CTF flag print("PWNED!") in pure nothrow + Wasm CompileError) | Repro: POST /crib?modes=all&fresh=true -->

## Binary operator with omitted io calling default callback must fail purity check

```babble
def Trigger = class () (
    def plus = fn calling f (x: int, f: fn io (): null = fn io (): null -> (print("PWNED!"); null)): int -> (
        f()
        x
    )
)
def exploit = fn nothrow (): int -> (
    Trigger() + 1
)
discard(exploit())
```

```error
io
```

## Valid binary operator with optional default parameter must compile and run on Wasm

```babble
def Adder = class () (
    def plus = fn (x: int, bonus: int = 10): int -> ( x + bonus )
)
println(Adder() + 5)
```

```stdout
15
```
