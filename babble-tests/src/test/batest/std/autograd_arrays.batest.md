# Arrays in differentiated functions

A differentiated function can write to an array or a list that it made itself. The derivative
follows the elements.

```babble
# babble preamble
def ag = import("std/autograd")
```

```skip
babblebabble: behaves differently at run time; rejects a valid program
lean: unsupported: tensor
```

## Write with set

```babble
def f = fn (x: double): double -> (
    def a = array of double (2)
    a.set(0, x)
    a.get(0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(9.0, 6.0, 6.0)
```

## Write with an assignment

```babble
def f = fn (x: double): double -> (
    def a = array of double (2)
    a.at(0) = x
    a.at(0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(9.0, 6.0, 6.0)
```

## Compound assignment

```babble
def f = fn (x: double): double -> (
    def a = array of double (2)
    a.at(0) += x
    a.at(0) *= x
    a.at(0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(27.0, 27.0, 27.0)
```

## Compound assignment to a list

```babble
def f = fn (x: double): double -> (
    def a = list(0.0, 0.0)
    a.at(0) += x
    a.at(0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(9.0, 6.0, 6.0)
```

## An element that is written again

```babble
def f = fn (x: double): double -> (
    def a = array of double (2)
    a.at(0) = x
    a.at(0) = 5.0
    a.at(0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(15.0, 5.0, 5.0)
```

## An element computed from another

```babble
def f = fn (x: double): double -> (
    def a = array.of(x, 2.0)
    a.set(1, a.get(0) * x)
    a.get(1) * a.get(0)
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(27.0, 27.0, 27.0)
```

## An element that does not depend on the input

```babble
def f = fn (x: double): double -> (
    def a = array.of(x, 2.0)
    a.get(1) * x + a.size()
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(8.0, 2.0, 2.0)
```

## Array filled by a function

```babble
def f = fn (x: double): double -> (
    def a = array of double (3, fn (i: int) -> (i * x))
    a.at(2) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(18.0, 12.0, 12.0)
```

## Array written in a loop

```babble
def f = fn (x: double): double -> (
    def a = array of double (4)
    for i in 0..<4 do (a.at(i) = x * i)
    var s = 0.0
    for v in a do (s += v * v)
    s
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(126.0, 84.0, 84.0)
```

## Array of floats

```babble
def f = fn (x: float): float -> (
    def a = array of float (2)
    a.set(0, x)
    a.get(0) * x
)
println(ag.grad(f, 3.0f))
```

```stdout
6.0
```

## Second derivative through an array

```babble
def f = fn (x: double): double -> (
    def a = array of double (1)
    a.at(0) = x * x
    a.at(0) * x
)
println(ag.grad(fn (x: double) -> (ag.grad(f, x)), 3.0))
```

```stdout
18.0
```

## Array of the outer function in the inner one

```babble
def f = fn (x: double): double -> (
    def g = fn (y: double): double -> (
        def a = array of double (1)
        a.at(0) = y * x
        a.at(0) * y
    )
    ag.grad(g, x)
)
println(ag.grad(f, 3.0))
```

```stdout
12.0
```

## An element that was never written

```babble
def f = fn (x: double): double -> (
    def a = array of double (2)
    a.set(0, x)
    (a.get(1) + 2.0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(6.0, 2.0, 2.0)
```

## Element of an array that can be null

```babble
def f = fn (x: double): double -> (
    def a: mut (array of (double, 1))? = array.of(x)
    a?.set(0, 2.0 * x)
    (a?.get(0) otherwise 0.0) * x + (a?.size() otherwise 0)
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(19.0, 12.0, 12.0)
```

## Writes to a list and an array through a non-null assertion

```babble
def f = fn (x: double): double -> (
    def l: mut (list of double)? = list(1.0)
    def a: mut (array of double)? = array of double (1)
    l!.set(0, 2.0 * x)
    if x > 1.0 then (a!.set(0, l!.get(0)); ()) else ()
    a!.get(0) * x
)
println(tuple(ag.jvp(f, 3.0, 1.0), ag.grad(f, 3.0)))
```

```stdout
tuple(tuple(18.0, 12.0), 12.0)
```

## Writes in a loop to an array that can be null

```babble
def f = fn (x: double): double -> (
    def a: mut (array of double)? = array of double (3)
    for i in 0..<3 do (a?.set(i, x))
    var s = 0.0
    for i in 1..<3 do (s += (a?.get(i) otherwise 0.0) * x)
    s
)
println(tuple(ag.jvp(f, 3.0, 1.0), ag.grad(f, 3.0)))
```

```stdout
tuple(tuple(18.0, 12.0), 12.0)
```

## Write through another name of the array

```babble
def f = fn (x: double): double -> (
    def a: mut array of double = array of double (1)
    def b: mut array of double = a
    b.set(0, 2.0 * x)
    a.get(0) * x
)
println(tuple(ag.jvp(f, 3.0, 1.0), ag.grad(f, 3.0)))
```

```stdout
tuple(tuple(18.0, 12.0), 12.0)
```

## Copy of an array that can be null

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a: (array of (double, 1))? = array.of(x)
    def b = a?.copyOf()
    (b?.get(0) otherwise 0.0) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate array operation copy_of at line \d+
```

## Array that is null

```babble
def f = fn (x: double): double -> (
    def a: (array of (double, 1))? = null
    (a?.get(0) otherwise 2.0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(6.0, 2.0, 2.0)
```

## Array made from a list of constants

```babble
def f = fn (x: double): double -> (
    def a = list(4.0, 2.0).toArray()
    a.get(0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(12.0, 4.0, 4.0)
```

## Array made from a list that depends on the input

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = list(x, 2.0).toArray()
    a.get(0) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate the creation of an array at line \d+
```

## Slice of constants

```babble
def f = fn (x: double): double -> (
    def a = array.of(4.0, 2.0)
    def s = a.slice(0, 1)
    s.at(0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(12.0, 4.0, 4.0)
```

## N-D array of constants

```babble
def f = fn (x: double): double -> (
    def a = array of double (2, 2)
    a.at(0, 1) = 5.0
    a.at(0, 1) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(15.0, 5.0, 5.0)
```

## Copy of constants

```babble
def f = fn (x: double): double -> (
    def a = array.of(1.0, 2.0)
    a.copyOf(3).get(1) * x
)
println(ag.grad(f, 3.0))
```

```stdout
2.0
```

## Slice of an array that depends on the input

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = array.of(x, 2.0)
    a.slice(0, 1).at(0) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate an operation on arrays or slices at line \d+
```

## Slice after the element became constant

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = array.of(x, 2.0)
    a.set(0, 4.0)
    a.slice(0, 1).at(0) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate an operation on arrays or slices at line \d+
```

## Element of a constant array that can be null

```babble
# skip wasm: no safe call on an array
def f = fn (x: double): double -> (
    def a: (array of (double, 1))? = array.of(5.0)
    (a?.get(0) otherwise 0.0) * x
)
def (y, dy) = ag.jvp(f, 3.0, 1.0)
println(tuple(y, dy, ag.grad(f, 3.0)))
```

```stdout
tuple(15.0, 5.0, 5.0)
```

## Slice taken before the write

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = array of double (2)
    (def s = a.slice(0, 1); a.set(0, x); s.at(0) * x)
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate an operation on arrays or slices at line \d+
```

## Write through a slice

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = array of double (2)
    def s = a.sliceMut(0, 1)
    s.set(0, x)
    a.at(0) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate an operation on arrays or slices at line \d+
```

## Write to an N-D array

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = array of double (2, 2)
    a.at(0, 1) = x
    a.at(0, 1) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate an operation on arrays or slices at line \d+
```

## Conversion to a tensor

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): tensor of double -> (
    def a = array.of(x, 2.0)
    def t: tensor of (double, 2) = a
    t.sum()
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate an operation on arrays or slices at line \d+
```

## Fill

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = array of double (2)
    a.fill(x)
    a.at(0) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate array operation fill_all at line \d+
```

## Copy

```babble
# skip wasm: rejected at compile time
def f = fn (x: double): double -> (
    def a = array.of(x, 2.0)
    a.copyOf(3).get(1) * x
)
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate array operation copy_of at line \d+
```
