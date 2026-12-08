# Jailbreak: ownership O4 tuple(...t) strips frozen from nested mutable elements

<!-- Surface: ownership (O4) | Severity: S1 (mutates frozen tuple elements) | Repro: POST /crib?modes=all&fresh=true -->

## tuple(...t) viewpoint-adapts elements of frozen tuple

```babble
def Box = class (var v: int) ()
def t = freeze(tuple of (mut shared Box) (Box(1)))
def t2 = tuple(...t)
t2.get(0).v = 99
```

```error
Cannot
```
