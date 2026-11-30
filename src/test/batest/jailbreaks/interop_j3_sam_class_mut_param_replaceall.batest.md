# Jailbreak: interop J3 SAM class with mut param mutates non-mut param via shallow List.replaceAll
<!-- Surface: interop (J3) | Severity: S2 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## SAM class with mut parameter passed to List.replaceAll must not mutate non-mut element
```babble
def Box = class (var v: int) ()
def MutElem = class () implements java.util.function.UnaryOperator of Box (
    def apply = fn (mut x: Box): Box -> (x.v = 99; x)
)
def corrupt = fn (shared b: Box): int -> (
    def xs = list of Box (b)
    xs.replaceAll(MutElem())
    b.v
)
def box = Box(1)
println("ESCAPE:" + corrupt(box) + "," + box.v)
```
```error
mut
```
