# Jailbreak: ownership O2 try/catch grants mut shared to catch bindings and skips checkTransfer on throw

<!-- Surface: ownership (O2) | Severity: S2 (thrown shared object mutated through catch binding) | Repro: POST /crib?modes=all&fresh=true -->

`TryEffectAnalyzer.evalTry` unconditionally assigns `Capability.MUT_SHARED` to any `catch c: T`
binding whose type is not deeply immutable, while `TryEffectAnalyzer.evalThrow` omits
`checkTransfer`. Throwing a `shared` (`const shared`) object allows the `catch` clause to mutate it.

```babble
;; babble preamble
def MyErr = class (var v: int) ()
```

## Catching a thrown local shared object must not allow mutation

```babble
def s: shared MyErr = freeze(MyErr(1))
def r = try (
    throw s
    0
) catch c: MyErr then (
    c.v = 99
    c.v
)
assert(s.v == 1 and r == 0)
```

```error
# error regex
.*(Cannot assign to field|Cannot transfer|const|shared).*
```

## Catching a shared object thrown through a helper must not allow mutation

```babble
def g = fn (s: shared MyErr) -> (throw s)
def s: shared MyErr = freeze(MyErr(1))
def r = try (
    g(s)
    0
) catch c: MyErr then (
    c.v = 99
    c.v
)
assert(s.v == 1 and r == 0)
```

```error
# error regex
.*(Cannot assign to field|Cannot transfer|const|shared).*
```
