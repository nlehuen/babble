# Sequential BabbleSession inputs (----------): state persistence, shadowing, functions, and errors across in...

References: BIP004 (sessions & REPL)

```skip
wasm, interpreter-babble-wasm-o2: session case (no Wasm REPL)
interpreter-lean: session
```

## Case 1

```babble
# babble session
def x = 10
var acc = 0
```

```babble
# babble session
def inc = fn io (k: int): int -> ( acc += k; acc )
assert(x == 10)
assert(inc(5) == 5)
```

```babble
# babble session
def x = "shadowed"
assert(x == "shadowed")
assert(inc(3) == 8)
```

```babble
# babble session
acc = 100
assert(inc(1) == 101)
```

## Cross-input assignment cannot widen type already committed in previous input

```babble
# babble session
# skip interpreter-babble-jvm-o2: expects a front-end error
var v = 1
```

```babble
# babble session
v = 2.5
```

```diagnostic
error[E0201]: Type error: expected int, got double
  --> <input>:1:5
   |
 1 | v = 2.5
   |     ^^^
```

## Shadowing with def in subsequent input changes type cleanly for later code

```babble
# babble session
# skip interpreter-babble-jvm-o2: uses Java classes
def v = 1
def readOld = fn (): int -> ( v + 10 )
```

```babble
# babble session
def v = 2.5
assert(v == 2.5)
assert(string(classof(v)) == "java.lang.Double")
assert(readOld() == 11)
```

## Unknown name referenced in later session input fails statically

```babble
# babble session
# skip interpreter-babble-jvm-o2: expects a front-end error
def x = 1
```

```babble
# babble session
print(missingName)
```

```diagnostic
error[E0101]: No such name: missingName
  --> <input>:1:7
   |
 1 | print(missingName)
   |       ^^^^^^^^^^^
```

## Runtime error in a later session input aborts the session with that input's diagnostic

```babble
# babble session
def keep = 42
```

```babble
# babble session
assert(keep == 42)
assert(keep == 0, "later input failed")
```

```error
later input failed
```

## An earlier input's definitions are defined in a later input, whatever their source offsets

```babble
# babble session
# This comment pushes the definitions below past the offsets of their uses in the next input,
# which once made them look used before their definition (not nothrow, not associative).
def k = 5
def sAdd = fn (a: int, b: int): int -> (a + b)
```

```babble
# babble session
def f = fn nothrow (): int -> (k)
def sWrap = fn commutative associative (a: int, b: int): int -> (sAdd(a, b))
println(f() + sWrap(3, 10))
```

```stdout
18
```
