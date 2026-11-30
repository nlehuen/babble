# Soundness regressions: `opt` (`R5`) & `interop` (`J3`) value parity across the interpreter, compiled code and WebAssembly

Promoted from `BIP032` round 17 quarantine (`interop_j3_interpreter_natural_order_compare.batest.md`, `opt_r5_sccp_abs_min_value_boxed_long.batest.md`, `opt_r5_wasm_collection_double_hashcode.batest.md`) and round 18 (`opt_r5_wasm_method_used_before_definition.batest.md`): a Java method a non-public JDK class specializes (`Overloads.resolveMethodDetailed`), an `int` constant `-O2` folds (`HirSccpBounds`, `HirVerifier`), the hash of collections, arrays and ranges (`Range.hash`, the WebAssembly runtime's `java_hash`), and a method a class body reaches before its `def` (the WebAssembly `$mdef` counter, `WasmConstructorEmitter.methodTdzOrdinals`).

## compare on a natural-order Comparator works in every mode

`Comparator.naturalOrder()` is a constant of a package-private enum whose `compare(Comparable, Comparable)` the interpreter reaches through its public bridge.

```babble
def nat: java.util.Comparator of int = java.util.Comparator.naturalOrder()
println(nat.compare(1, 2))
```

```stdout
-1
```

## compare on the JDK's other non-public specialized comparators works in every mode

```babble
def r: java.util.Comparator of int = java.util.Collections.reverseOrder()
println(java.lang.String.CASE_INSENSITIVE_ORDER.compare("a", "B"))
println(r.compare(1, 2))
```

```stdout
-1
1
```

## Math.abs of a volatile MIN_VALUE folds to an int at -O2

```babble
def m = fn volatile (): int -> ( -2147483648 )
def id = fn io (i: int): string -> ( string(i) )
println(id(java.lang.Math.abs(m())))
```

```stdout
-2147483648
```

## A collection's hashCode hashes its double elements with Double.hashCode

```babble
println(list(2.0).hashCode())
println(list(-0.0).hashCode())
println(list(0.0 / 0.0).hashCode())
println(set(2.0).hashCode())
println(entry(2.0, 1).hashCode())
```

```stdout
1073741855
-2147483617
2146959391
1073741824
1073741825
```

## A collection's hashCode hashes floats, negative ints, shorts and bytes as Java does

```babble
println(list(float(2.0), float(1.5)).hashCode())
println(list(-4).hashCode() + list(short(-4)).hashCode() + list(byte(-4)).hashCode())
println(map(entry(2.0, -0.0)).hashCode())
```

```stdout
-4193343
81
-1073741824
```

## A primitive array hashes as Arrays.hashCode

```babble
println(array.of(2.0, -0.0).hashCode())
println(array.of(1, 2).hashCode())
```

```stdout
1073742785
994
```

## A range hashes its bounds, inclusiveness, step and direction the same in every backend

```babble
println((0.5..2.0).hashCode())
println((1..3).hashCode() == (1L..3L).hashCode())
println(('a'..'c').hashCode() == ("a".."c").hashCode())
println((1..<9).step(2).reversed().hashCode())
```

```stdout
267522563
true
true
2381690
```

## A field initializer calling a method defined below it fails in every mode

A class body runs in order: a method is a member defined when its `def` runs, so reaching it earlier fails, before its arguments are evaluated.

```babble
def C = class () (
    def a: int = this.m((print("arg "); 1))
    def m = fn (k: int): int -> ( k )
)
println(C().a)
```

```error
Member used before definition: m
```

## A field initializer reading a method value defined below it fails in every mode

```babble
def o = object (
    def f: fn (): int = this.m
    def m = fn (): int -> ( 5 )
)
println(o.f())
```

```error
Member used before definition: m
```

## A method reached through an interface, a helper or a closure before its def fails in every mode

```babble
def I = interface ( def m: fn (): int )
def callI = fn (i: I): int -> ( i.m() )
def C = class () implements I (
    def h = fn (): int -> ( this.m() )
    def a: int = callI(this)
    def m = fn (): int -> ( 5 )
)
println(C().a)
```

```error
Member used before definition: m
```

## Methods defined above an initializer, init clauses and closures called later reach every method

```babble
def C = class () (
    def m = fn (): int -> ( 5 )
    def a: int = this.m()
    var b: int = 0
    def f: fn (): int = fn (): int -> ( this.n() )
    init ( this.b = this.n() )
    def n = fn (): int -> ( this.a + this.m() )
)
def c = C()
println(c.b + c.f())
```

```stdout
20
```
