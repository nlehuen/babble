# Jailbreak: types T6 Type.TypeAlias capability prefix is discarded on instantiation and resolution

<!-- Surface: types (T6) | Severity: S2 (mut alias degraded to const borrowed; shared alias accepts unmoved mut unique) | Repro: POST /crib?modes=all&fresh=true -->

`TypeAnnotations.aliasOf` parses the capability prefix on `def MutBox = type mut Box` or
`def SharedBox = type shared Box` and stores `alias.capability()`, but `instantiateAlias`,
`resolveTypeCapability`, `resolveStoredTypeArgCaps`, and `ExpressionTyper.visitAsExpression` unwrap
`alias.aliased()` and drop `alias.capability()`.

```babble
;; babble preamble
def Box = class (var x: int) ()
```

## Type alias with mut prefix must preserve mut capability on local binding

```babble
def MutBox = type mut Box
def f = fn (): int -> (
    def b: MutBox = Box(1)
    b.x = 2
    b.x
)
assert(f() == 2)
```

## Type alias with shared prefix must reject unmoved mut unique argument

```babble
def SharedBox = type shared Box
def f = fn (b: SharedBox): int -> (b.x)
def m = Box(1)
assert(f(m) == 1)
```

```error
# error regex
.*(Cannot transfer|Cannot implicitly freeze|freeze).*
```
