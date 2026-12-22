# String concatenation, comparisons, Java String methods, and errors

References: BIP011 (transparent string type)

## Case 1

```babble
assert("a" + "b" == "ab")
assert("a" + 1 == "a1")
assert("a" + null == "anull")
assert("a" + true == "atrue")
var s = "hi"
s += 42
s += "!"
assert(s == "hi42!")
```

## Error: Not a number: "a"

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
print(1 + "a")
```

```diagnostic
error[E0208]: Not a number: "a"
  --> <input>:1:11
   |
 1 | print(1 + "a")
   |           ^^^
```

## Error: Not a number: null

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
print(null + "a")
```

```diagnostic
error[E0208]: Not a number: null
  --> <input>:1:7
   |
 1 | print(null + "a")
   |       ^^^^

error[E0208]: Not a number: "a"
  --> <input>:1:14
   |
 1 | print(null + "a")
   |              ^^^
```

## Case 4

```babble
assert("abc" == "abc")
assert("abc" < "abd")
assert("b" > "a")
assert("a" <= "a")
assert(not ("b" >= "c"))
```

## Case 5

```babble
# skip interpreter-lean: unsupported: member length of string
assert("hello".length() == 5)
```

## Error: Not a number: "a" (2)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
print(1 - "a")
```

```diagnostic
error[E0208]: Not a number: "a"
  --> <input>:1:11
   |
 1 | print(1 - "a")
   |           ^^^
```

## Error: Not a number: "a" (3)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
print("a" * 2)
```

```diagnostic
error[E0208]: Not a number: "a"
  --> <input>:1:7
   |
 1 | print("a" * 2)
   |       ^^^
```

## Error: Not comparable: s and 1

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def s = "abc"
print(s < 1)
```

```diagnostic
error[E0232]: Not comparable: s and 1
  --> <input>:2:7
   |
 2 | print(s < 1)
   |       ^^^^^
```

## String replace and repeat edge cases (`BIP073-I3`)

```babble
# skip interpreter-lean: unsupported: member replace of string
assert("abc".replace('z', 'x') == "abc" and "abca".replace('a', 'Z') == "ZbcZ")
assert("foo".replace("o", "XY") == "fXYXY" and "ab".replace("", "-") == "-a-b-")
assert("".replace("", "x") == "x" and "foo".replace("z", "y") == "foo")
assert("ab".repeat(0) == "" and "ab".repeat(1) == "ab" and "x".repeat(5) == "xxxxx" and "ab".repeat(4) == "abababab")
```

## String split and indexOf edge cases (`BIP073-I3`)

```babble
# skip babblebabble: splitLiteral does not strip trailing empty strings or take a limit
# skip interpreter-lean: unsupported: member split of string
assert("a,b,,".split(",") == array.of("a", "b"))
assert("a::b::".split("::", -1) == array.of("a", "b", ""))
assert("ababa".indexOf("aba", 1) == 2 and "ababa".lastIndexOf("aba", 4) == 2)
assert("abc".lastIndexOf("", 9) == 3 and "xyz".split(",") == array.of("xyz"))
```

## ASCII and Unicode case folding, trim, strip, and isBlank (`BIP073-I3`)

```babble
# skip interpreter-lean: unsupported: member toLowerCase of string
assert("hello".toLowerCase() == "hello" and "HeLLo".toLowerCase() == "hello")
assert("HELLO".toUpperCase() == "HELLO" and "ß".toUpperCase() == "SS" and "aß".toUpperCase() == "ASS")
assert("aBc".equalsIgnoreCase("AbC") and not "a@".equalsIgnoreCase("a`"))
assert(" \t\n".isBlank() and not " \u00A0 ".isBlank() and "  hi  ".strip() == "hi" and "hi".trim() == "hi")
```

## Integer formatting boundaries and Unicode decimal parsing (`BIP073-I3`)

```babble
# skip interpreter-lean: unsupported: Unicode decimal digit parsing
assert("" + (-2147483648) == "-2147483648" and "" + 2147483647 == "2147483647" and "" + 0 == "0")
assert("" + (-9223372036854775807L - 1L) == "-9223372036854775808" and "" + 9223372036854775807L == "9223372036854775807")
assert(int("  \u0661\u0662 ") == 12 and long("-\u0967\u0968\u0969") == -123L)
```
