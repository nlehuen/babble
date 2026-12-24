# InlinePass preserves flow-narrowed primitive VarReads

Regression test for `InlinePass` direct parameter substitution (`BIP088` dogfooding of `std/test`): when a non-primitive parameter `v: any?` is flow-narrowed inside `match v case is byte` (or `is short`/`is int`) and passed to `ProvenConvert`, direct substitution with an `Object` `VarRead` or `Const` must not drop the narrowed primitive kind.

```skip
interpreter-lean: unsupported: 'match'
```

## Inlined match is byte with generic VarRead and Const args

```babble
def fmt = fn (v: any?): string -> (
    match v
        case is byte then ("b:" + int(v))
        case is short then ("s:" + int(v))
        else ("other")
)
def wrap of T = fn (x: T): string -> (fmt(x))
print(wrap(byte(7)), "|", wrap(short(12)), "|", fmt("hello"), "|", fmt(null))
```

```stdout
b:7|s:12|other|other
```
