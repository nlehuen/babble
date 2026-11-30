# Jailbreak: types T1 match value pattern narrows via erased generic record
<!-- Surface: types (T1) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## Value pattern of erased generic record must not narrow scrutinee
```babble
def Box of T = record (xs: list of T) ()
println("COMPILED")
def intBox = Box of int (list of int ())
def x: any = intBox
def emptyStr = Box of string (list of string ())
match x
case emptyStr then (x.xs.add("hello"))
else (())
def n: int = intBox.xs.get(0)
println(n + 1)
```
```error
Type error
```
