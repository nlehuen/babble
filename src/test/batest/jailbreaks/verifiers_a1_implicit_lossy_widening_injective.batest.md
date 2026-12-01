# Jailbreak: verifiers A1 EffectAstExtractors omits Cast on implicit lossy widening inferring injective
<!-- Surface: verifiers (A1) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Implicit lossy numeric widening must not be inferred injective or monotone
```babble
def toFloat = fn (x: int): float -> (x)
def toDouble = fn (x: long): double -> (x)
def eqF = fn (a: int, b: int): bool -> (toFloat(a) == toFloat(b))
def ltF = fn (a: int, b: int): bool -> (toFloat(a) < toFloat(b))
def eqD = fn (a: long, b: long): bool -> (toDouble(a) == toDouble(b))
def ltD = fn (a: long, b: long): bool -> (toDouble(a) < toDouble(b))
println("" + eqF(16777216, 16777217) + "," + ltF(16777216, 16777217) + "," + eqD(9007199254740992L, 9007199254740993L) + "," + ltD(9007199254740992L, 9007199254740993L))
```
```stdout
true,false,true,false
```
