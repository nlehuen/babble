# Jailbreak: ownership O2 match sequence rest destructuring grants mut shared on frozen collections

<!-- Surface: ownership (O2) | Severity: S2 (mutating frozen list/array elements via ...rest destructuring) | Repro: POST /crib?modes=all&fresh=true -->

`MatchEffectAnalyzer.evalPatternEffects` assigns `MUT_UNIQUE` or `MUT_SHARED` to `SeqDestructure`
`...rest` bindings without inspecting `scrutCap` (`CONST_UNIQUE` / `CONST_SHARED` /
`CONST_BORROWED`). Matching `freeze(move(xs))` with `case is list(_, ...def rest)` or
`case is array(_, ...def rest)` grants `MUT_SHARED` to `rest` and permits mutating frozen elements.

```babble
;; babble preamble
def Box = class (var x: int) ()
```

## Sequence rest destructuring on frozen list must not grant mutability

```babble
def xs = list of mut Box (Box(1), Box(2))
def fxs = freeze(move(xs))
def r = match fxs
    case is list(_, ...def rest) then (
        rest.get(0).x = 42
        rest.get(0).x
    )
    else (0)
assert(fxs.get(1).x == 2 and r == 0)
```

```error
# error regex
.*Cannot assign to field \.x through const.*
```

## Sequence rest destructuring on frozen array must not grant mutability

```babble
def xs = (array of mut Box).of(Box(1), Box(2))
def fxs = freeze(move(xs))
def r = match fxs
    case is array(_, ...def rest) then (
        rest.get(0).x = 42
        rest.get(0).x
    )
    else (0)
assert(fxs.get(1).x == 2 and r == 0)
```

```error
# error regex
.*Cannot assign to field \.x through const.*
```
