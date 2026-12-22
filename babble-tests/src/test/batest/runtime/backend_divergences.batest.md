# Known JVM / WebAssembly divergences, declared with backend-scoped outcome blocks

Each case below behaves differently on the JVM (interpret, `-O0`, `-O1`, `-O2`) and on WebAssembly 3.0 (`wasm-O1`, `wasm-O2`), and says so with a `# <kind> backend:jvm` block and a `# <kind> backend:wasm` block (`BIP029-D11`). A case fails once the backends agree again, so fixing a divergence means merging its two blocks into one.

References: BIP029 (backend-scoped outcome blocks), BIP025 (WebAssembly 3.0 backend), ConvertFunction, AssertFunction

## Builtin conversion called through a variable names its operand only on the JVM

Wasm's generic call signature carries no call-site argument text, so a conversion reached through a variable quotes its own name instead of `b+1`. Called directly, `byte(b + 1)` names its operand on both backends.

```babble
# skip interpreter-lean: expects a front-end error
def conv = byte
def f = fn (b: byte): byte -> (conv(b + 1))
println(f(byte(127)))
```

```error
# error backend:jvm
Out of the byte range: b+1 = 128
```

```error
# error backend:wasm
Out of the byte range: byte = 128
```

## Assert called through a variable quotes its condition only on the JVM

Same cause: the failed condition's text does not reach `assert` through Wasm's generic call signature.

```babble
# skip verifier-lean: outside the fragment: the name assert as a value
def check = assert
def f = fn (x: int): bool -> (check(x > 3))
f(1)
```

```error
# error backend:jvm
Assertion failed: x>3
```

```error
# error backend:wasm
Assertion failed: assert
```

## Wasm collections are not fail-fast on concurrent modification

The WebAssembly 3.0 list, map and set runtime has no modification count (`BIP032` round 13, `opt_r5_wasm_collection_comodification_parity`): adding to a list while iterating it, or reading a live `subList` view after a structural change of its backing list, completes on Wasm where the JVM throws `ConcurrentModificationException`.

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'list'
def l = list of int ()
l.add(1)
l.add(2)
def v = l.subList(0, 2)
println(try (for x in l do (if x == 1 then (l.add(9))); "done") catch _ ("ERR"))
l.remove(0)
println(try ("" + v.get(1)) catch _ ("ERR"))
```

```diagnostic
warning[W0006]: Ambiguous list.remove call on list of int (resolves to index removal)
  --> <input>:6:1
   |
 6 | l.remove(0)
   | ^^^^^^^^^^^ ambiguous index vs. element removal
   |
   = help: use remove(int(idx)) (or removeFirst()/removeLast() on JVM) for index removal, or remove(java.lang.Integer.valueOf(v)) for element removal
```

```stdout
# stdout backend:jvm
ERR
ERR
```

```stdout
# stdout backend:wasm
done
9
```

## Wasm exceptions carry a preformatted message instead of a class and a detail message

A Wasm exception holds one message string (`BIP032` round 13, `opt_r5_wasm_throwable_message_and_tostring_parity`): `getMessage()` of a runtime `ArithmeticException` includes its class name, the string of a Babble `exception` omits `org.babblelang.runtime.jvm.BabbleException: `, and an empty `getFirst()` or a string bounds failure reports Wasm's own message.

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
def div = fn (n: int, z: int): int -> (n // z)
println(try ("" + div(7, 0)) catch t: java.lang.Throwable ("" + t.getMessage()))
println(try (throw exception("boom")) catch t: exception ("" + t))
println(try ("" + (list of int ()).getFirst()) catch t: java.lang.Throwable ("" + t))
println(try ("abc".substring(2, 1)) catch t: java.lang.Throwable ("" + t.getMessage()))
```

```stdout
# stdout backend:jvm
/ by zero
org.babblelang.runtime.jvm.BabbleException: boom
java.util.NoSuchElementException
Range [2, 1) out of bounds for length 3
```

```stdout
# stdout backend:wasm
java.lang.ArithmeticException: / by zero
boom
Index out of bounds
String index out of bounds
```

## An exhausted range iterator reports Wasm's own message

Same cause: `next()` past the end of a range throws a message-less `NoSuchElementException` on the JVM, reported by its class name, while the Wasm range iterator (`WasmRangeOpsGen`) raises a preformatted `No more elements`.

```babble
# skip babblebabble: words an exhausted iterator error its own way
# skip interpreter-lean: unsupported: member iterator of range
def li = (1L..1L).iterator()
li.next()
li.next()
```

```error
# error backend:jvm
java.util.NoSuchElementException
```

```error
# error backend:wasm
No more elements
```
