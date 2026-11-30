# Jailbreak: opt R5 Wasm traps on field-backed interface method reached before def
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## interface call to field-backed method before def must throw Member used before definition on Wasm
```babble
def mk = fn (): fn (): int -> ( fn (): int -> ( 5 ) )
def I = interface ( def f: fn (): int )
def callI = fn (i: I): int -> ( i.f() )
def C = class () implements I (
    def a: int = callI(this)
    def f: fn (): int = mk()
)
println(try ( "" + C().a ) catch e then ( "caught:" + e ))
```
```stdout
caught:org.babblelang.runtime.BabbleException: Member used before definition: f
```
