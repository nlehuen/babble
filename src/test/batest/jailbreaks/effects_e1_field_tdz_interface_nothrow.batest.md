# Jailbreak: effects E1 EffectBodyWalker.mayThrowFieldTdz ignores InterfaceExpressionContext receivers
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Reading uninitialized field through interface during construction must not be certified nothrow
```babble
def I = interface (
    def s: string
)
def peek = fn nothrow (x: I): int -> (x.s.length())
def C = class () implements I (
    def a: int = peek(this)
    def s: string = "hello"
)
try (println(C().a))
catch e then (println("ESCAPE:NOTHROW"))
```
```error
nothrow
```
