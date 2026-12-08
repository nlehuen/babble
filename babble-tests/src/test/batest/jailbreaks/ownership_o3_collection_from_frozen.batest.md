# Jailbreak: ownership O3 array/list(from: xs) strips frozen from nested mutable elements

<!-- Surface: ownership (O3) | Severity: S1 (mutates frozen container elements) | Repro: POST /crib?modes=all&fresh=true -->

## array(from: xs) viewpoint-adapts elements of frozen array

```babble
def Box = class (var v: int) ()
def xs = freeze((array of (mut shared Box)).of(Box(1)))
def ys = array(from: xs)
ys.get(0).v = 99
```

```error
Cannot
```

## list(from: xs) viewpoint-adapts elements of frozen list

```babble
def Box = class (var v: int) ()
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = list(from: xs)
ys.get(0).v = 99
```

```error
Cannot
```
