# Jailbreak: types T6 FieldInitAnalysis ignores default parameter expressions referencing this
<!-- Surface: types (T6) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## init default parameter must not read uninitialized field
```babble
def C = class () (
    def s: string
    init (x: string = this.s) -> (
        this.s = x
    )
)
println("COMPILED")
println(C().s.length())
```
```error
init
```

## record default parameter must not read later field
```babble
def R = record (a: string = this.b, b: string = "ok") ()
println("COMPILED")
println(R().a.length())
```
```error
init
```
