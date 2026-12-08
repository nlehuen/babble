# Jailbreak: verifiers A5 AlgebraicVerifier float min ITE violates Double.compare monotonicity on -0.0

<!-- Surface: verifiers (A5) | Severity: S2 (false monotone proof on -0.0 vs +0.0) | Repro: POST /crib?modes=all&fresh=true -->

## Float min ITE with -0.0 is not monotone under Double.compare

```babble
def bad = fn monotone (x: double): double -> (
    if x <= -0.0 then (x) else (-0.0)
)
bad(0.0)
```

```error
violates monotone guarantee
```
