# Jailbreak: ownership O2 generic record/class modal kind and constructor capability holes
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Generic record constructor returns const unique when instantiated with mut Box
```babble
def Box = class (var v: int) ()
def Wrap of T = record (f: T) ()
def b = Box(1)
def s: mut shared Box = b
def w = Wrap of mut Box (s)
def fw: shared Wrap of mut Box = w
def fb: shared Box = fw.f
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Generic record with nullable T? field is treated as deeply immutable even for mut Box
```babble
def Box = class (var v: int) ()
def Opt of T = record (f: T?) ()
def b = Box(1)
def s: mut shared Box = b
def o: shared Opt of mut Box = Opt of mut Box (s)
def fb: shared Box = o.f!
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Generic record with explicit mut T field is treated as deeply immutable on shared Box
```babble
def Box = class (var v: int) ()
def Hold of T = record (f: mut T) ()
def b = Box(1)
def s: mut shared Box = b
def h: shared Hold of shared Box = Hold of shared Box (s)
def fb: shared Box = h.f
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Record containing a generic record instantiated with mut Box is treated as deeply immutable
```babble
def Box = class (var v: int) ()
def Wrap of T = record (f: T) ()
def Outer = record (w: Wrap of mut Box) ()
def b = Box(1)
def s: mut shared Box = b
def w = Wrap of mut Box (s)
def o = Outer(w)
def fo: shared Outer = o
def fb: shared Box = fo.w.f
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
