# Jailbreak: types T2 CollectionCallChecker asymmetric array(from:) and broken list(from:)

<!-- Surface: types (T2) | Severity: S2 (array of Box(from: mutArr) aliases mut elements into const shared; list(from: mutList) fails) | Repro: POST /crib?modes=all&fresh=true -->

In `CollectionCallChecker`, `checkArrayCall` only blocks `const -> mut`, allowing
`(array of Box)(from: mutArr)` to alias `mut Box` elements into a `const shared` `array of Box`
where subsequent mutation through `mutArr` is visible through `roArr`. Conversely,
`checkContainerFactoryCall` omits the inferred element capability when `resolvedCaps == null`,
causing untyped `list(from: mutList)` to fail with `expected java.lang.Iterable(Box), got list(mut Box)`.

```babble
;; babble preamble
def Box = class (var v: int) ()
```

## Creating const shared array of Box from mut Box array must be rejected

```babble
def mutArr = (array of mut Box).of(Box(1))
def roArr = (array of Box)(from: mutArr)
mutArr.get(0).v = 99
assert(roArr.get(0).v == 1)
```

```error
# error regex
.*(Type error|Cannot transfer|mut|const).*
```

## Untyped list(from: mutList) must preserve mut element capability like array(from: mutArr)

```babble
def mutList = list of (mut Box)(Box(1))
def copy = list(from: mutList)
assert(copy.get(0).v == 1)
```
