# Jailbreak: ownership O2 Java generic factories and field reads lose or forge capabilities
<!-- Surface: ownership (O2) / interop (J2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Java Optional.of launders mut shared Box into const shared Optional element
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def opt = java.util.Optional.of(s)
def fb: shared Box = opt.get()
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Java List.of and Collections.singletonList launder mut shared Box to const shared elements
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def xs = java.util.List.of(s)
def fb: shared Box = xs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Java Collections.unmodifiableList and List.copyOf launder mut list elements to const shared
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def xs = list of mut Box (s)
def uxs = java.util.Collections.unmodifiableList(xs)
def fb: shared Box = uxs.get(0)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Reading public Java reference field on const shared Java object yields mut shared
```babble
def g = java.awt.GridBagConstraints()
def fg: shared java.awt.GridBagConstraints = freeze(move(g))
def ins: mut shared java.awt.Insets = fg.insets!
ins.top = 99
println("ESCAPE:" + fg.insets!.top)
```
```error
Cannot
```
