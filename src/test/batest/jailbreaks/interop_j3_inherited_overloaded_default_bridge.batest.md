# Jailbreak: interop J3 ClassGen omits defaultOverloadFunctionIds and drops inbound Java bridge checks
<!-- Surface: interop (J3) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Inherited overloaded Babble interface default must enforce inbound checks on Java bridge
```babble
println("COMPILED")
def Base = interface (
    def apply = overload (
        fn (s: string): int -> (s.length()),
        fn (a: int, b: int): int -> (a + b)
    )
)
def Impl = class () implements Base, java.util.function.Function of (string, int) ()
def a: any = Impl()
def raw = a as java.util.function.Function
println(raw.apply(42))
```
```error
Type error
```
