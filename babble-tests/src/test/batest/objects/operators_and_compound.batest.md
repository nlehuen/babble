# Operator overloading (plus, minus, times, div, neg), compound assignments, and operator errors

References: BIP002 (operator methods)

```babble
# babble preamble
def Vec = record (x: double, y: double) (
    def plus = fn (o: Vec): Vec -> ( Vec(this.x + o.x, this.y + o.y) )
    def minus = fn (o: Vec): Vec -> ( Vec(this.x - o.x, this.y - o.y) )
    def times = fn (k: double): Vec -> ( Vec(this.x * k, this.y * k) )
    def div = fn (k: double): Vec -> ( Vec(this.x / k, this.y / k) )
    def neg = fn (): Vec -> ( Vec(-this.x, -this.y) )
)

def Empty = class ()
```

## Case 1

```babble
def a = Vec(2.0, 3.0)
def b = Vec(1.0, 1.5)
assert(a + b == Vec(3.0, 4.5))
assert(a - b == Vec(1.0, 1.5))
assert(a * 2.0 == Vec(4.0, 6.0))
assert(a / 2.0 == Vec(1.0, 1.5))
assert(-a == Vec(-2.0, -3.0))
```

## Case 2

```babble
var v = Vec(1.0, 2.0)
v += Vec(2.0, 1.0)
v -= Vec(0.5, 0.5)
v *= 2.0
v /= 5.0
assert(v == Vec(1.0, 1.0))
```

## Division produces double, so compound /= on an int field fails type checking

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
var calls = 0
def getBox = fn io (b: mut shared Box): mut shared Box -> ( calls += 1; b )
def b = Box(10)
getBox(b).x += 5
getBox(b).x -= 3
getBox(b).x *= 2
getBox(b).x /= 4
```

```diagnostic
error[E0201]: Type error: expected int, got double
  --> <input>:17:1
   |
17 | getBox(b).x /= 4
   | ^^^^^^^^^^^^^^^^
```

## Compound assignment on a member field evaluates the receiver expression only once

```babble
def Box = class (var x: double)
var calls = 0
def getBox = fn io (b: mut shared Box): mut shared Box -> ( calls += 1; b )
def b = Box(10.0)
getBox(b).x += 5
getBox(b).x -= 3
getBox(b).x *= 2
getBox(b).x /= 4
assert(b.x == 6.0)
assert(calls == 4)
```

## Error: No such member: plus

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def e = Empty()
print(e + 1)
```

```diagnostic
error[E0210]: No such member: plus
  --> <input>:11:7
   |
11 | print(e + 1)
   |       ^^^^^
```

## Error: No such member: neg

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def e = Empty()
print(-e)
```

```diagnostic
error[E0210]: No such member: neg
  --> <input>:11:7
   |
11 | print(-e)
   |       ^^
```

## Error: Not a number: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def dyn = fn (v: any): any -> ( v )
var x: any = dyn(true)
x += 1
```

```diagnostic
error[E0208]: Not a number: x
  --> <input>:12:1
   |
12 | x += 1
   | ^^^^^^
```

## Compound assignment on captured closure variable and record-typed field

```babble
def counter = fn () -> (
    var count = 0
    fn () -> ( count += 1 )
)
def next = counter()
assert(next() == 1 and next() == 2)

def Particle = class () (
    var position = Vec(0.0, 0.0)
    def move = fn mut (d) -> ( this.position += d )
)
def p = Particle()
p.move(Vec(1.0, 1.0))
p.move(Vec(2.0, 3.0))
assert(p.position == Vec(3.0, 4.0))
```
