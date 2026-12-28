# Significant newlines, semicolons, continuations, and unary minus precedence

References: BIP012 (predicate-free LL(1)/LL(2) grammar, significant newlines), Babble.g4

## Case 1

```babble
def a = 1 +
  2 *
  3
def b =
  10
def s = "x" +
  "y"
assert(a == 7)
assert(b == 10)
assert(s == "xy")
```

## Error: Syntax error: unexpected '+'

```babble
# skip interpreter-lean: expects a front-end error
"x"
  + "y"
```

```diagnostic
error[E0010]: Syntax error: unexpected '+'
  --> <input>:2:3
   |
 2 |   + "y"
   |   ^ expected end of input, ';', or newline
```

## Case 3

```babble
# skip interpreter-lean: stuck: Not a function: null
def C = class (def x: int) ( def inc = fn (): C -> ( C(this.x + 1) ) )
def v = C(1)
  .inc()
  .inc()
  .x
def n: C? = null
def nv = n
  ?.inc()
  ?.x
assert(v == 3)
assert(nv == null)
```

## Newline before unary minus separates two expressions; inline unary minus binds tighter than * and +

```babble
def a = 5
def b = 3
def r = (
  discard(a)
  -b
)
assert(r == -3)
assert(-a * b == -15)
assert(-a + b == -2)
```

## Semicolons and empty block with any? annotation evaluate to null

```babble
# skip verifier-lean: outside the fragment: comparison with null
def e: any? = ()
def x = 1; def y = 2; ; def z = x + y
assert(e == null)
assert(z == 3)
```

## Unannotated empty block cannot infer a concrete type

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def e = ()
```

```diagnostic
error[E0202]: Missing type: e
  --> <input>:1:1
   |
 1 | def e = ()
   | ^^^^^^^^^^
```

## Call juxtaposition is suppressed across newlines: f\n(10) assigns f then evaluates (10)

```babble
def f = fn (x: int): int -> ( x + 1 )
def r = f
(10)
assert(r(10) == 11)
```

## Newlines and comments in fn headers after ':' and before '->' (BIP103-I1)

```babble
def area = fn (
    # Width in meters
    width: int,
    height: int # Height in meters
):
    # Area in square meters
    int -> (
    width * height
)

def perimeter = fn (
    width: int, # Width
    height: int # Height
): int # Perimeter
-> (
    2 * (width + height)
)

def doubleIt = fn (x: int)
-> (
    x * 2
)

def fnTyped: fn (
    x: int
):
    # Result
    int = fn (x: int): int -> (x + 1)

assert(area(3, 4) == 12)
assert(perimeter(3, 4) == 14)
assert(doubleIt(5) == 10)
assert(fnTyped(6) == 7)
```
