# Null-safe calls on nullable arrays and slices of any rank

References: `BIP108` (`BIP108-D4`, `BIP108-D7`).

A null receiver yields null and leaves the arguments unevaluated.

```babble
# babble preamble
def row = fn (present: bool): (array of int)? -> (if present then ((array of int).of(1, 2, 3)) else (null))
def grid = fn (present: bool): (array of (int, dyn, dyn))? -> (
    if present then ((array of (int, 2, 3)).of(1, 2, 3, 4, 5, 6)) else (null)
)
def view = fn (present: bool): (slice of (int, dyn, dyn))? -> (grid(present)?.asSlice())
```

```skip
babblebabble: rejects a valid program; reports a different diagnostic
interpreter-lean: unsupported: 'array'; unsupported: function with array; expects a compile-time diagnostic
```

## Metadata of an absent array or slice is null

```babble
assert(row(false)?.rank() == null and row(false)?.dim(0) == null)
assert(row(false)?.shape() == null and row(false)?.isContiguous() == null)
assert(grid(false)?.rank() == null and grid(false)?.dim(1) == null and grid(false)?.size() == null)
assert(view(false)?.shape() == null and view(false)?.isContiguous() == null)
```

## Metadata of a present array or slice

```babble
assert(row(true)?.rank() == 1 and row(true)?.dim(0) == 3 and row(true)?.isContiguous() == true)
assert(row(true)?.shape() == (array of int).of(3))
assert(grid(true)?.rank() == 2 and grid(true)?.dim(1) == 3 and grid(true)?.size() == 6)
assert(view(true)?.shape() == (array of int).of(2, 3) and view(true)?.isContiguous() == true)
```

## Element access through a nullable grid and view

```babble
assert(grid(true)?.at(1, 2) == 6 and grid(true)?.get(0, 1) == 2 and view(true)?.at(1, 0) == 4)
assert(grid(false)?.at(1, 2) == null and view(false)?.get(0, 0) == null)
```

## Views of an absent receiver are null

```babble
assert(row(false)?.slice(0..<2) == null and row(false)?.flattenView() == null)
assert(row(false)?.sliceAxis(0, 0..<2) == null and row(false)?.chunks(2) == null)
assert(grid(false)?.slice(0, _) == null and grid(false)?.select(0, 1) == null)
assert(grid(false)?.transpose() == null and grid(false)?.copyOf() == null)
assert(view(false)?.splitAt(1) == null and view(false)?.permute(1, 0) == null)
```

## Rank-1 views of a present array

```babble
assert(row(true)?.slice(0..<2)?.size() == 2 and row(true)?.flattenView()?.size() == 3)
assert(row(true)?.sliceAxis(0, 1..<3)?.size() == 2 and row(true)?.chunks(2)?.size() == 2)
assert(row(true)?.slice((0..<3).step(2))! == (array of int).of(1, 3).asSlice())
```

## Views of a present grid

```babble
assert(grid(true)?.slice(1, _) == (array of int).of(4, 5, 6).asSlice())
assert(grid(true)?.select(1, 2) == (array of int).of(3, 6).asSlice())
assert(grid(true)?.transpose()?.at(2, 1) == 6 and grid(true)?.copyOf() == grid(true))
assert(view(true)?.permute(1, 0)?.at(2, 0) == 3 and view(true)?.flattenView()?.size() == 6)
```

## A null receiver leaves the arguments unevaluated

```babble
var calls = 0
def index = fn io (): int -> (calls += 1; 1)
discard(grid(false)?.at(index(), index()))
assert(calls == 0)
discard(grid(true)?.at(index(), index()))
assert(calls == 2)
```

## The receiver of a null-safe call is evaluated once

```babble
var calls = 0
def next = fn io (): (array of (int, dyn, dyn))? -> (calls += 1; grid(true))
assert(next()?.dim(0) == 2 and calls == 1)
```

## Legacy rank-1 slice members through a nullable array

```babble
assert(row(true)?.slice(0, 2)?.size() == 2 and row(true)?.sliceLen(1, 2)?.size() == 2)
assert(row(false)?.slice(0, 2) == null and row(false)?.sliceLen(1, 2) == null)
```
