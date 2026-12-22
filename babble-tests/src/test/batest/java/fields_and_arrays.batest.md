# Java instance/static fields, reflective Java arrays, and field assignment errors

References: BIP001, BIP008 (static typing on Java fields)

```skip
babblebabble: uses Java classes; expects a front-end error
interpreter-lean: stuck: No such name: java; expects a front-end error
```

## Case 1

```babble
# skip wasm: not portable: java.awt.Point
def pt = java.awt.Point(3, 4)
def origX = pt.x
pt.x = 10
pt.y += 6
assert(origX == 3)
assert(pt.x == 10)
assert(pt.y == 10)
assert(java.lang.Integer.MIN_VALUE == -2147483648)
```

## Case 2

```babble
# skip wasm: not portable: java.*
def Array = java.lang.reflect.Array
def arr = Array.newInstance(java.lang.Integer.TYPE, 3)
Array.setInt(arr, 0, 10)
Array.setInt(arr, 1, 20)
Array.setInt(arr, 2, 30)
assert(Array.getLength(arr) == 3)
assert(Array.getInt(arr, 0) + Array.getInt(arr, 2) == 40)
```

## Error: Cannot assign final field: java.lang.Integer.MAX_VALUE

```babble
java.lang.Integer.MAX_VALUE = 0
```

```diagnostic
error[E0213]: Cannot assign final field: java.lang.Integer.MAX_VALUE
  --> <input>:1:1
   |
 1 | java.lang.Integer.MAX_VALUE = 0
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected int, got string

```babble
def pt = java.awt.Point(1, 2)
pt.x = "nope"
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:2:8
   |
 2 | pt.x = "nope"
   |        ^^^^^^
```
