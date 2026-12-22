# BIP045 zoo: Enclosure 4 — Dead-Code, Dead-Store & Exception Pruning

[← Enclosure 3 — Value Numbering, CSE & Store Forwarding (`-O2`)](value_numbering.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 5 — Function Inlining & Higher-Order Specialization →](inlining.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §6 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

<a id="Z4.1"></a>

## Z4.1 — Backward-Liveness Dead-Store & Dead-Accumulator Elimination

Exhibit [Z4.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z4.1) of BIP045.

```babble
# skip babblebabble: expects front-end warnings
def sumOnly = fn (n: int): int -> (
    var live = 0
    var dead = 1
    var i = 0
    while i < n do (
        live += i
        dead = dead * 3 + 1
        i += 1
    )
    live
)
```

```diagnostic
warning[W0017]: Variable 'dead' is assigned or updated, but its value is never read
  --> <input>:3:5
   |
 3 |     var dead = 1
   |     ^^^^^^^^^^^^ modified but never read
```

```babble
# babble equivalent fn=sumOnly
def sumOnly = fn (n: int): int -> (
    var live = 0
    var i = 0
    while i < n do (
        live += i
        i += 1
    )
    live
)
```

<a id="Z4.2"></a>

## Z4.2 — Unused Pure Expression & `discard(...)` Elimination

Exhibit [Z4.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z4.2) of BIP045.

```babble
def work = fn (x: int): int -> (
    discard(x * x + 1)
    discard(0..x)
    x + 1
)
```

```babble
# babble equivalent fn=work
def work = fn (x: int): int -> (
    x + 1
)
```

<a id="Z4.3"></a>

## Z4.3 — Unreachable Code Truncation

Exhibit [Z4.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z4.3) of BIP045.

```babble
# skip babblebabble: expects front-end warnings
def early = fn io (x: int): int -> (
    if x < 0 then (
        return 0
        println("unreachable")
    )
    x
)
```

```diagnostic
warning[W0015]: Unreachable statement after diverging control flow
  --> <input>:4:9
   |
 4 |         println("unreachable")
   |         ^^^^^^^^^^^^^^^^^^^^^^ never executed
```

```babble
# babble equivalent fn=early
def early = fn io (x: int): int -> (
    if x < 0 then (
        return 0
    )
    x
)
```

<a id="Z4.4"></a>

## Z4.4 — Dead `catch` Elimination on `nothrow` `try` Blocks

Exhibit [Z4.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z4.4) of BIP045.

```babble
# skip babblebabble: expects front-end warnings
def safeAdd = fn (a: int, b: int): int -> (
    try (
        a + b
    ) catch _: exception (
        -1
    )
)
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:4:7
   |
 4 | |     ) catch _: exception (
 5 | |         -1
 6 | |     )
   | |^
```

```babble
# babble equivalent fn=safeAdd
def safeAdd = fn (a: int, b: int): int -> (
    a + b
)
```

[← Enclosure 3 — Value Numbering, CSE & Store Forwarding (`-O2`)](value_numbering.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 5 — Function Inlining & Higher-Order Specialization →](inlining.batest.md)
