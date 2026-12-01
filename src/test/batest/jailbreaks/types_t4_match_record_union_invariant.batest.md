# Jailbreak: types T4 MatchTyper merges union of generic records into invariant mutable field
<!-- Surface: types (T4) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## Destructuring union of generic records must not merge invariant type arguments into mutable field
```babble
println("COMPILED")
def Box of T = record (xs: list of T) ()
def s = list of string ("hi")
def x: Box of string | Box of int = Box of string (s)
match x
case is Box (def xs) then (xs.add(42))
println(s.get(1).length())
```
```error
Type error
```
