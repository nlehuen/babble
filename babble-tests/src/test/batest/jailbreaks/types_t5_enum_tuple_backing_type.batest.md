# Jailbreak: types T5 EnumChecker omits Type.Tuple in backing-type validation

<!-- Surface: types (T5) | Severity: S1 (accepts NaN double and fn io in enum backing type) | Repro: POST /crib?modes=all&fresh=true -->

## Enum backing type rejects tuple containing double

```babble
def E = enum of (tuple of (double)) (
    def A = tuple(0.0 / 0.0)
)
E.A.value
```

```error
Enum backing type
```

## Enum backing type rejects tuple containing function

```babble
def E = enum of (tuple of (fn io (): int)) (
    def A = tuple(fn io (): int -> (1))
)
E.A.value
```

```error
Enum backing type
```
