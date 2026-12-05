# Jailbreak: types T1 legacy Type.Function constructors drop returnCapability on generic instantiation

<!-- Surface: types (T1) | Severity: S2 (shared and mut unique return capabilities silently downgraded) | Repro: POST /crib?modes=all&fresh=true -->

Six legacy 3-arg/6-arg `new Type.Function(...)` call sites (`TypeAnnotations.declaredType`,
`TypeChecker.recursiveSignature`, `TypeChecker.callableSignatures`,
`CallSolver.instantiateFunctionValue`, `CallSolver.instantiateCapturedCallings`,
`TypeAnnotations.memberPatternForArrayCheck`) omit `returnCapability()`, defaulting `shared` to
`CONST_BORROWED` and `mut unique` to `CONST_UNIQUE`.

```babble
;; babble preamble
def Box = class (var v: int) ()
```

## Generic function value must preserve shared return capability upon instantiation

```babble
def makeBox of T: fn (x: T): shared Box = fn (x: T): shared Box -> (freeze(Box(1)))
def f = makeBox of int
def b: shared Box = f(1)
assert(b.v == 1)
```

## Generic function value must preserve mut unique return capability upon instantiation

```babble
def makeBox of T: fn (x: T): mut unique Box = fn (x: T): mut unique Box -> (Box(1))
def f: fn (int): mut unique Box = makeBox of int
def b = f(1)
def fb: shared Box = freeze(move(b))
assert(fb.v == 1)
```
