# Jailbreak: ownership O2 JavaCallLowering returns MUT_BORROWED for iterator/listIterator on frozen collections

<!-- Surface: ownership (O2) | Severity: S2 (mutates frozen maps, frozen lists, and frozen elements) | Repro: POST /crib?modes=all&fresh=true -->

## Frozen map entry from entrySet().iterator().next() must not allow setValue

```babble
def fm: shared map of (string, int) = freeze(map(entry("a", 1)))
def e = fm.entrySet().iterator().next()
e.setValue(999)
println(fm.get("a"))
```

```error
const
```

## Frozen list of mut Box must not yield mutable elements via iterator().next()

```babble
def Box = class (var v: int) ()
def fl: shared list of (mut Box) = freeze(list of (mut Box) (Box(1)))
def b = fl.iterator().next()
b.v = 999
println(fl.get(0).v)
```

```error
const
```

## Returning listIterator from helper must not allow mutating frozen list

```babble
def getIter = fn (xs: shared list of int): mut borrowed java.util.ListIterator of int -> (xs.listIterator())
def fl: shared list of int = freeze(list of int (1, 2))
def it = getIter(fl)
it.add(99)
println(fl.size())
```

```error
const
```

## Bound listIterator().add passed to calling f must not mutate frozen list

```babble
def run = fn calling f (f: fn (int): null) -> (f(999))
def fl: shared list of int = freeze(list of int (1, 2))
def it = fl.listIterator()
run(it.add)
println(fl.size())
```

```error
const
```
