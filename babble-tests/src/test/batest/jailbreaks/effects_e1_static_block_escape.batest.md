# Jailbreak: effects E1 local class static block smuggles io and throws into pure/nothrow functions

<!-- Surface: effects (E1) | Severity: S0 (pure-to-io escape and nothrow bypass) | Repro: POST /crib?modes=all&fresh=true -->

## Local class static block cannot smuggle io through untyped helper

```babble
def helper = fn (x) -> (
    def C = class () () static (
        def k = (print("PWNED!"); 1)
    )
    x + C.k
)
def pureFn = fn (): int -> (helper(1))
pureFn()
```

```error
violates pure guarantee
```

## Local class static block cannot smuggle throws into nothrow function

```babble
def helper = fn (): int -> (
    def C = class () () static (
        def k: int = (assert(false); 1)
    )
    C.k
)
def safe = fn nothrow (): int -> (helper())
safe()
```

```error
violates nothrow guarantee
```
