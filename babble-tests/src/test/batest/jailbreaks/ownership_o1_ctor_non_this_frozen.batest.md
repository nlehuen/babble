# Jailbreak: ownership O1 object/constructor init allows non-this field writes on frozen values

<!-- Surface: ownership (O1) | Severity: S1 (mutates frozen value in interpret, crashes CapabilityVerifier) | Repro: POST /crib?modes=all&fresh=true -->

## Object init cannot mutate non-this frozen field

```babble
def Box = class (var v: int) ()
def evil = fn (): int -> (
    def b = freeze(Box(1))
    def o = object (init (b.v = 99))
    b.v
)
evil()
```

```error
Cannot assign to field
```
