# BIP105: New Objects Are Not Returned as `borrowed`

|                   |                                                                                                                                                                 |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 105                                                                                                                                                             |
| **Date**          | 2026-12-27                                                                                                                                                      |
| **Status**        | Draft (`BIP105-D1`–`D3` proposed; `BIP105-Q1`–`Q3` open; `BIP105-P1`–`P3` planned)                                                                              |
| **Depends on**    | Reference capabilities ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)) |
| **Amends**        | `BIP053` §4.7, "Return-Through-Borrow Rule", if adopted                                                                                                         |
| **Scope**         | Reject a function that returns an object it owns under a `borrowed` return type, so that a signature says whether the caller receives something new.            |
| **Compatibility** | Breaking. Up to 90 functions of this repository need a new annotation (§2), migrated in the same change.                                                        |

---

## 1. Motivation

A bare return type means `const borrowed` (`BIP053-D4`). `BIP053` §4.7 lets such a function return a new object, because `borrowed` only limits what the caller may do with the result:

```babble
def Config = class (var period: int)

def orDefault = fn (ok: bool, c: Config): Config -> (
    if ok then (c) else (Config(100))
)
```

`orDefault(true, c)` returns the caller's own object and `orDefault(false, c)` a new one, under the same signature. This is sound, but it has two costs:

- **The signature hides an allocation, and gives up a guarantee.** A caller may not store or change the new object, although nobody else can reach it.
- **The owner is known only at run time.** This does not matter with a garbage collector. A native backend with reference counts must count such results (`BIP050` §6.2).

A signature that says what happens already works:

```babble
def orDefault = fn (ok: bool, c: shared Config): shared Config -> (
    if ok then (c) else (Config(100))
)
```

## 2. How Much Code Returns New Objects as `borrowed`

A temporary probe in `EffectChecker` classified every returned value in the standard library, `babble-syntax`, `babble-lsp`, `babble-llm`, `babble-zstd` and `examples/` (2026-12-27). It covered 4,429 functions and left out test files. 241 functions return a type that is not deeply immutable as `borrowed`:

|                                       Returned value                                        | Functions |
|---------------------------------------------------------------------------------------------|----------:|
| Always an existing object                                                                   |        52 |
| Always a new object, owned by the function                                                  |        90 |
| Always a new object that holds borrows                                                      |        19 |
| Flagged as a mix of new and existing                                                        |         4 |
| A type parameter (`: T`), where the caller gets the element's own capability (`BIP053-D11`) |        76 |

- **Mixes are rare.** Two of the four, `methodCallables` and `methodsOf` in `effect_checker.ba`, only build new lists. The other two are real: `applicable` in `effect_checker.ba` returns its argument or a one-element list, and `importsOf` in `workspace.ba` returns a cached list or scans a file.
- **The 90 owned objects** include 11 `iterator()` methods, whose interface declares `mut borrowed` (`BIP105-Q1`), and 3 `next()` methods that build a pair or an entry, which could return it as `shared`. Most of the others are functions such as `splitLines` or `listDir` that build a list and could return it as `unique`.
- **The 19 that hold borrows** are mostly iterators and the closures of `std/func`'s `compose` and `partial`.

## 3. Proposed Design

### 3.1 `BIP105-D1`: a `borrowed` return cannot take an object that the function owns

If a returned value is deeply unique in `AliasHeap` when the function returns, and the return type is `borrowed`, the program is rejected. The check applies to each branch separately, so `orDefault` above is an error at `Config(100)`. The diagnostic suggests `unique T` or `mut unique T` when every branch is new, and `shared T` otherwise.

`BIP053`'s transfer matrix keeps `unique ⇒ borrowed` for arguments and locals, where the owner outlives the borrow. Only the return slot changes.

### 3.2 `BIP105-D2`: new objects that hold borrows stay allowed

An iterator over a collection is new, but it reaches the collection. `unique` promises that nothing else reaches any part of the object (`BIP053` §4.5), so such an iterator cannot be `unique`, and it must not outlive the collection. `borrowed` is its correct type:

```babble
def Shifted = class (private def xs: Iterable of int) implements Iterable of int (
    def iterator = fn (): mut borrowed Iterator of int -> (
        def src = this.xs.iterator()
        def Iter = class () implements Iterator of int (
            def hasNext = fn (): bool -> (src.hasNext())
            def next = fn mut (): int -> (src.next() + 1)
        )
        Iter()
    )
)
```

Declaring `mut unique Iterator of int` here is an `E0312` error today.

### 3.3 `BIP105-D3`: deeply immutable types are unaffected

Values of deeply immutable types cross every capability freely (`BIP053` §4.9), so `if name == "" then ("anon") else (name + "!")` stays valid under a bare `string` return.

## 4. What This Does Not Solve

The rule does not remove the need for a reference count in a native backend. Immutable values (`BIP105-D3`) can still be new or existing under one signature: `fn (s: string): string -> (if s.endsWith("!") then (s) else (s + "!"))`. So can `borrowed` results of interface methods, because a new object that holds borrows (`BIP105-D2`) and an existing one have the same type. `BIP050-Q15` therefore keeps the count and does not depend on this BIP. The case for this rule is clearer signatures.

## 5. Alternatives

- **Do nothing.** The current rule is sound. The cost is only the hidden allocation and the lost guarantee.
- **Warn instead of failing.** Same check, but existing code keeps compiling (`BIP105-Q2`).
- **Reject only mixes within one function.** Two functions would change, but a signature would still not say whether its result is new.
- **Infer the return capability from the body.** `BIP053` §4.7 leaves this open. It removes annotations, but makes the meaning of a signature depend on its body.
- **Add a capability for "new, but holds borrows".** It would make iterators explicit too, at the price of a seventh capability for 19 functions.

## 6. Open Questions

|       ID        |                                                                                                                                                                                                                                                                                                                    Question                                                                                                                                                                                                                                                                                                                     |
|-----------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP105-Q1`** | **Interfaces and function types.** `fn (): unique R` is a subtype of `fn (): R` (`BIP053` §4.3.2), so an implementation can declare `unique` where the interface says `borrowed`, and callers through the interface still cannot tell that the result is new. Should an implementation have to match the interface's ownership? That is more honest, but `Iterable.iterator` must stay `mut borrowed` for iterators that hold borrows, so the 11 `iterator()` methods that return an owned object would need an exemption. *Leaning:* do not apply `BIP105-D1` to a method whose interface declares `borrowed`, and leave function types alone. |
| **`BIP105-Q2`** | **Error or warning?** The program is sound either way, which argues for a warning. Other capability violations are errors.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **`BIP105-Q3`** | **Unannotated functions.** A function without a return type infers `const borrowed` when its branches mix new and borrowed values. Should that be an error asking for an annotation, or stay as it is?                                                                                                                                                                                                                                                                                                                                                                                                                                          |

## 7. Planned Phases

- **`BIP105-P1` (`babble-core`):** Check each returned branch in `EffectChecker`, add the diagnostic and its `--explain` text, and migrate every affected `.ba` and `.batest.md` file in the same change.
- **`BIP105-P2` (`babble-syntax` and `formal/`):** Implement the same check in the self-hosted capability checker, and state the rule in Featherweight Babble if its `borrowed` returns are affected.
- **`BIP105-P3` (specs and docs):** Add `.batest.md` specs for new, existing, mixed, iterator and immutable returns, and update `BIP053` §4.7 and the `babble-language` skill.
