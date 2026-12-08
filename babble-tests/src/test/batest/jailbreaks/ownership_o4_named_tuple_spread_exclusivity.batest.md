# Jailbreak: ownership O4 spreading a named tuple whose elements alias one Box into two mut parameters bypasses exclusivity

<!-- Surface: ownership (O4) | Severity: S1 (two mut borrows of the same Box at one call site, all modes) | Repro: POST /crib?modes=all&fresh=true -->

## Spreading a tuple holding the same Box twice into two mut parameters fails exclusivity

```babble
def Box = class (var v: int) ()
def addInto = fn (a: mut Box, b: mut Box): int -> (a.v += b.v; b.v += a.v; a.v + b.v)
def t = fn io (): int -> (
    def b = Box(1)
    def tp = tuple of (mut shared Box, mut shared Box) (b, b)
    addInto(...tp)
)
t()
```

```error
Exclusivity error: mut target tp aliases argument tp
```
