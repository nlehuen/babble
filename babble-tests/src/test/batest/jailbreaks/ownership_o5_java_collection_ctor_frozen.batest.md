# Jailbreak: ownership O5 Java collection constructor strips frozen from nested mutable elements

<!-- Surface: ownership (O5) | Severity: S1 (mutates frozen list elements via ArrayList ctor) | Repro: POST /crib?modes=all&fresh=true -->

## ArrayList copy constructor viewpoint-adapts elements of frozen list

```babble
def Box = class (var v: int) ()
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = java.util.ArrayList of (mut shared Box) (xs)
ys.get(0).v = 99
```

```error
Cannot
```
