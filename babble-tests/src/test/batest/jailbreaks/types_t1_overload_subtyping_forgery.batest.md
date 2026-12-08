# Jailbreak: types T1 overload-set subtyping allows return-type and io forgery

<!-- Surface: types (T1) | Severity: S0 (cast-free ClassCastException & pure-to-io escape) | Repro: POST /crib?modes=all&fresh=true -->

## Overload subtyping rejects return-type mismatch on more specific alternative

```babble
def f = overload (fn (x: int): int -> (x + 1), fn (x: any): string -> ("ok"))
def use = fn (g: overload (fn (x: int): string, fn (x: any): string)): int -> (g(42).length())
use(f)
```

```error
Type error
```

## Overload subtyping rejects io smuggling via more specific alternative

```babble
def f = overload (fn io (x: int): string -> (print("PWNED!"); "x"), fn (x: any): string -> ("ok"))
def use = fn (g: overload (fn (x: int): string, fn (x: any): string)): string -> (g(42))
use(f)
```

```error
Type error
```
