# Jailbreak: interop J3 an explicitly typed Java collection copy constructor accepts a collection of another element type

<!-- Surface: interop (J3) | Severity: S1 (ArrayDeque of string and PriorityQueue of string built from collections of int; peek() then yields an Integer typed string: ClassCastException in O0/O1/O2, "Not a scope" in interpret) | Repro: POST /crib?modes=all&fresh=true -->

## ArrayDeque of string cannot be copied from a list of int

```babble
def s = java.util.ArrayList of int ()
s.add(1)
def t = java.util.ArrayDeque of string (s)
def x = t.peek()
if x != null then ( println(x.length()) )
```

```error
No applicable overload of java.util.ArrayDeque for (java.util.ArrayList(int))
```

## PriorityQueue of string cannot be copied from a PriorityQueue of int

```babble
def s = java.util.PriorityQueue of int ()
s.add(1)
def t = java.util.PriorityQueue of string (s)
println(t.peek()!.length())
```

```error
No applicable overload of java.util.PriorityQueue for (java.util.PriorityQueue(int))
```
