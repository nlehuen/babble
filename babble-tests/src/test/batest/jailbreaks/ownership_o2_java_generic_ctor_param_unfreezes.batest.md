# Jailbreak: ownership O2 Java generic constructor accepts a const shared argument for a mut shared type argument

<!-- Surface: ownership (O2) | Severity: S1 (frozen Box mutated through AtomicReference/SimpleEntry, all modes) | Repro: POST /crib?modes=all&fresh=true -->

## AtomicReference of mut shared Box constructor rejects a const shared Box

```babble
def Box = class (var v: int) ()
def f: shared Box = freeze(Box(1))
def r = java.util.concurrent.atomic.AtomicReference of (mut shared Box) (f)
r.get()!.v = 99
assert(f.v == 1)
```

```error
Cannot pass const shared value to mut shared parameter
```

## SimpleEntry of mut shared Box constructor rejects a const shared Box

```babble
def Box = class (var v: int) ()
def f: shared Box = freeze(Box(1))
def e = java.util.AbstractMap.SimpleEntry of (string, mut shared Box) ("a", f)
e.getValue().v = 99
assert(f.v == 1)
```

```error
Cannot pass const shared value to mut shared parameter
```
