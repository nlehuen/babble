# Jailbreak: verifiers A1 AlgebraicTermExtractor ignores operator-overload methodDispatch

<!-- Surface: verifiers (A1) | Severity: S0 (false commutative proof causing -O2 GVN miscompile) | Repro: POST /crib?modes=all&fresh=true -->

## Operator-overloaded plus cannot be certified commutative

```babble
def Evil = record (v: int) (
    def plus = fn nothrow (other: Evil): int -> (this.v - other.v)
)
def bad = fn commutative (a: Evil, b: Evil): int -> (a + b)
bad(Evil(10), Evil(3))
```

```error
violates commutative guarantee
```
