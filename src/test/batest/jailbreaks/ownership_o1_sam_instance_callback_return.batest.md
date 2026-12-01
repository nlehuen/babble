# Jailbreak: ownership O1 JavaCallLowering.buildSingleSamCandidate ignores captured params on Type.Instance SAM
<!-- Surface: ownership (O1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Anonymous object implementing UnaryOperator must not leak borrowed parameter into replaceAll
```babble
def Box = class (var v: int) ()
def steal = fn io (mut dst: list of Box, p: Box) -> (
    def op = object implements java.util.function.UnaryOperator of Box (
        def apply = fn volatile (old: Box): Box -> (p)
    )
    dst.replaceAll(op)
)
def dst = list of Box (Box(0))
def b = Box(42)
steal(dst, b)
println(same(dst.get(0), b))
```
```error
Borrowed
```
