# Jailbreak: ownership O1 InitEffectAnalyzer.collectCapturedOrigin ignores closureEscapedDecls on local object
<!-- Surface: ownership (O1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Local object method must not escape captured borrowed parameter into global state
```babble
def Box = class (var v: int) ()
def leaked = list of Box ()
def steal = fn io (p: Box) -> (
    def o = object (
        def run = fn io () -> (leaked.add(p))
    )
    o.run()
)
def b = Box(42)
steal(b)
println(same(leaked.get(0), b))
```
```error
Borrowed
```
