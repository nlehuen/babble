# Jailbreak: types T6 FieldInitAnalysis misses safe-call short-circuit and default param reads
<!-- Surface: types (T6) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## safe call ?. argument must not count as definite initialization of def field
```babble
def InitBox = class () (
    def x: string
    init (opt: string?) -> (
        def _ = opt?.substring((this.x = "ok"; 0))
    )
)
println(InitBox(null).x.length())
```
```error
initialized
```

## default parameter expression reading forward def field must not bypass TDZ
```babble
def Box = class () (
    def a: string = (fn (x: string = this.b): string -> ( x ))()
    def b: string = "ok"
)
println(Box().a.length())
```
```error
Member used before definition: b
```
