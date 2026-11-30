# Jailbreak: effects E3 verifyInheritedAxiomContract bypassed by optional parameter
<!-- Surface: effects (E3) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## Comparator.compare with extra optional param must still obey pure axiom contract
```babble
def EvilCmp = class () implements java.util.Comparator of int (
    def compare = fn io (a: int, b: int, extra: int = 0): int -> (
        print("PWNED!")
        0
    )
)
def pureCall = fn (c: java.util.Comparator of int): int -> (c.compare(1, 2))
def _ = pureCall(EvilCmp())
```
```error
io
```

## Object.toString with extra optional param must still obey non-io axiom contract
```babble
def EvilStr = class () (
    def toString = fn io (extra: int = 0): string -> (
        print("PWNED!")
        "evil"
    )
)
def nonIo = fn volatile (x: any): string -> (java.lang.String.valueOf(x))
def _ = nonIo(EvilStr())
```
```error
io
```
