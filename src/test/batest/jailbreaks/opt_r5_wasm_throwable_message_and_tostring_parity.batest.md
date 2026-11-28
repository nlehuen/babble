# Jailbreak : opt R5 WebAssembly caught exceptions report different messages and strings
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true | Observed : parityDiff between interpret/O0/O1/O2 and wasm-O1/wasm-O2 -->

`getMessage()` and string conversion of a caught exception are portable, but the WebAssembly 3.0 runtime builds them differently from the JVM :

* `getMessage()` of a runtime `ArithmeticException` / `ArrayIndexOutOfBoundsException` is prefixed with the class name (`java.lang.ArithmeticException : / by zero`), where the JVM returns the bare detail message ;
* `"" + e` of a Babble `exception` (and of the conversion, cast, `!` and `assert` failures) is the bare message, where the JVM prints `org.babblelang.runtime.BabbleException: <message>` ;
* `getFirst()` on an empty list throws `Index out of bounds` instead of a message-less `java.util.NoSuchElementException` ;
* string `substring` / `charAt` bounds failures say `String index out of bounds` instead of the JDK's `Range [2, 1) out of bounds for length 3` / `Index 5 out of bounds for length 3`.

## Runtime exception messages agree in every backend

```babble
def div = fn (n: int, z: int): int -> (n // z)
println(try ("" + div(7, 0)) catch t: java.lang.Throwable then ("" + t.getMessage()))
def a = array.of(1, 2)
println(try ("" + a.get(5)) catch t: java.lang.Throwable then ("" + t.getMessage()))
```

```stdout
/ by zero
Index 5 out of bounds for length 2
```

## String conversion of a caught Babble exception agrees in every backend

```babble
println(try (throw exception("boom")) catch t: exception then ("" + t))
println(try ("" + int("x1")) catch t: java.lang.Throwable then ("" + t))
```

```stdout
org.babblelang.runtime.BabbleException: boom
org.babblelang.runtime.BabbleException: Not an int : "x1"
```

## Empty list getFirst throws NoSuchElementException in every backend

```babble
def l = list of int ()
println(try ("" + l.getFirst()) catch t: java.lang.Throwable then ("" + t.getMessage() + "|" + t))
```

```stdout
null|java.util.NoSuchElementException
```

## String bounds failures report the JDK message in every backend

```babble
println(try ("abc".substring(2, 1)) catch t: java.lang.Throwable then ("" + t.getMessage()))
println(try ("" + "abc".charAt(5)) catch t: java.lang.Throwable then ("" + t.getMessage()))
```

```stdout
Range [2, 1) out of bounds for length 3
Index 5 out of bounds for length 3
```
