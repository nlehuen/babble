# Jailbreak: types T2 nested nullable array covariance corrupts non-null array
<!-- Surface: types (T2) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## array of (array of string?) must not widen covariantly to array of any
```babble
def a = array.of((array of string?).of("ok"))
def b: array of any = a
def nonNull = array.of("hi")
b.set(0, nonNull)
a.get(0).set(0, null)
println(nonNull.get(0).length())
```
```error
Type error
```
