# Jailbreak: ownership O2 bulk addAll / varargs spread of a freeze()d list launders its const elements into a mut container

<!-- Surface: ownership (O2) | Severity: S1 (frozen element mutated through a mutable copy, all modes incl. wasm; Map.putAll of a freeze()d map has the same hole) | Repro: POST /crib?modes=all&fresh=true -->

## List.addAll of a freeze()d list into a mut list of mut Box is rejected

```babble
def Box = class (var v: int) ()
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = list of (mut shared Box) ()
ys.addAll(xs)
ys.get(0).v = 99
assert(xs.get(0).v == 1)
```

```error
Cannot copy const unique container elements into mutable container with mut element capability
```

## Spreading a freeze()d list into Collections.addAll of a mut list of mut Box is rejected

```babble
def Box = class (var v: int) ()
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = list of (mut shared Box) ()
java.util.Collections.addAll(ys, ...xs)
ys.get(0).v = 99
assert(xs.get(0).v == 1)
```

```error
Cannot pass const unique value to mut shared parameter
```
