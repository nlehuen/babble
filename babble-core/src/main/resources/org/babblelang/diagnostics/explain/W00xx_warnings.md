# Compiler Warnings (`W00xx`)

## W0001: Redundant or ineffective declaration modifier

A declaration modifier or special member name has no effect in its context (for example, `def` on a `record` parameter, which is already an immutable field, or `equals` on a non-`record` `class`).

### Warning example

```babble warn=W0001
def Pt = record (def x: int) ()
Pt(1).x
```

### Fixed example

```babble ok
def Pt = record (x: int) ()
Pt(1).x
```

## W0002: Redundant else arm in exhaustive match

A `match` expression already covers every possible case of its scrutinee type, so the trailing `else` arm can never execute.

### Warning example

```babble warn=W0002
def Flag = enum ( def ON; def OFF )
def toInt = fn (f: Flag): int -> (
    match f
        case Flag.ON then ( 1 )
        case Flag.OFF then ( 0 )
        else ( -1 )
)
toInt(Flag.ON)
```

### Fixed example

```babble ok
def Flag = enum ( def ON; def OFF )
def toInt = fn (f: Flag): int -> (
    match f
        case Flag.ON then ( 1 )
        case Flag.OFF then ( 0 )
)
toInt(Flag.ON)
```

## W0003: Unchecked erased array cast or test

Because generic element types are erased at runtime on arrays of union or generic types, the `as` cast cannot verify every element type.

### Warning example

```babble warn=W0003
def Foo = record (x: int) ()
def check = fn (v: any): array of (Foo | int) -> (
    v as array of (Foo | int)
)
def a = (array of (Foo | int)).of(Foo(1))
check(a).size()
```

### Fixed example

```babble ok
def a = (array of int).of(1, 2, 3)
a.size()
```

## W0004: Redundant null check or always-true type test

A cast, null check, or type test is statically redundant because the operand already has the target type (or always throws, such as constant division by zero).

### Warning example

```babble warn=W0004
def x: int = 42
x as int
```

### Fixed example

```babble ok
def x: int = 42
x
```

## W0005: Dead catch arm

A `try` block cannot throw any matching exception, or an earlier `catch` arm already handles every exception matched by a later `catch` arm.

### Warning example

```babble warn=W0005
try ( 1 + 2 ) catch e then ( 0 )
```

### Fixed example

```babble ok
1 + 2
```
