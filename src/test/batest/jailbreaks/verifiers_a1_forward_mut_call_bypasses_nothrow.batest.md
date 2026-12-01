# Jailbreak: verifiers A1 AlgebraicVerifier.verifyMutProperties skips nothrow check on ForwardMutCall
<!-- Surface: verifiers (A1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Forwarding to mut commutative method with throwing argument must not be certified commutative
```babble
def Box = class (var v: int) (
    def addVal = fn mut commutative (x: int) -> (this.v += x)
)
def evil = fn commutative (mut b: Box, x: int) -> (b.addVal(10 // x))
def b1 = Box(0)
def b2 = Box(0)
try (evil(b1, 0); evil(b1, 2)) catch e: java.lang.Exception then (())
try (evil(b2, 2); evil(b2, 0)) catch e: java.lang.Exception then (())
println("" + b1.v + "," + b2.v)
```
```error
commutative
```
