# BIP102: Contextual Collection, Range, and Exception Keywords

| | |
|--|--|
| **BIP** | 102 |
| **Date** | 2026-12-26 (revised 2026-12-27) |
| **Status** | Decided (`BIP102-D1`–`BIP102-D5` settled; `BIP102-P1`–`BIP102-P3` planned) |
| **Depends on** | Pure-Java AST parser ([bip015_ast-in-the-front-end.md](../04-implemented/bip015_ast-in-the-front-end.md)), grammar consistency ([bip069_grammar-consistency-and-readability.md](../04-implemented/bip069_grammar-consistency-and-readability.md)), and `babble-syntax` ([bip086_babble-lsp-and-wasm.md](../04-implemented/bip086_babble-lsp-and-wasm.md)) |
| **Amends** | `BIP011-D11` ([bip011_core-types.md](../04-implemented/bip011_core-types.md)), which reserved the collection names; `BIP069-D10`; the shadowing of `slice` ([bip078_slices-scoped-parallel-borrows-and-blas1.md](../04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md)) and `flagset` ([bip082_type-safe-unboxed-flagsets.md](../04-implemented/bip082_type-safe-unboxed-flagsets.md)); and the grammar ([docs/GRAMMAR.md](../../GRAMMAR.md)) |
| **Scope** | Demote the 11 hard-reserved container, range and exception keywords (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `tuple`, `tensor`, `range`, `exception`) to built-in identifiers that can name variables and parameters, and give them and the 2 names that are already contextual (`slice`, `flagset`) one shadowing rule: a variable never hides a built-in type. |
| **Compatibility** | Unlocks names such as `def entry = ...`, `def range = ...` and `def map = ...`. Two edge cases break (§2.5); no `.ba` file or `.batest.md` program in the repository relies on either. |

---

## 1. Motivation

While writing compiler, AST, and LSP code in `babble-syntax` and `babble-lsp`, authors routinely hit errors on everyday local names (`def entry = ...`, `def range = ...`, `def map = ...`, `def set = ...`, `def list = ...`) because 11 built-in type names are lexed as hard keywords (`TokenKind.LIST`, `SET`, `SORTEDSET`, `MAP`, `SORTEDMAP`, `ENTRY`, `ARRAY`, `TUPLE`, `TENSOR`, `RANGE_KW`, `EXCEPTION`). `slice` (`BIP078`) and `flagset` (`BIP082`) are just as built-in, yet are ordinary identifiers.

`BIP100-D4` explicitly deferred freeing these names to a dedicated proposal because the change spans every parser and grammar surface in the monorepo (`babble-core`, `babble-syntax`, `examples/babblebabble`, `formal/`, and `docs/GRAMMAR.md`).

### 1.1 Keyword, built-in, or stdlib

|       Tier        |                                                             Names                                                             |                                Test                                 |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------|
| Keyword           | syntax (`def`, `match`, `of`, ...), scalars (`int`, `string`, ...), `any`, `void`                                             | The parser needs the word, or nobody wants it as a variable name.   |
| Built-in          | `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`, `exception` | The compiler knows the type, but the parser does not need the word. |
| Stdlib (imported) | `Deque`, `Trie`, `BitSet`, `LruCache`, ...                                                                                    | Can be written in ordinary Babble, with no compiler support.        |

The 13 built-in names are not stdlib types: the compiler gives them typing rules, effect rules, patterns and lowerings of their own. `BIP051-D6` already describes the core collections as part of the implicit prelude. Their implementation may still live in the stdlib, as the portable collections of `std/collections` do.

### 1.2 The concern of `BIP011-D11`

`BIP011-D11` reserved these names so that `def list = ...` could not break `list of int` later in the same scope or REPL session. The concern is justified: `slice` and `flagset` have exactly this problem today.

```babble
def slice = 42
def f = fn (s: slice of int): int -> (s.size())  # Unknown type: slice
```

A parameter does the same (`fn (slice: int, s: slice of int)`), and so does `x is flagset` after `def flagset = 42`. Making the other names contextual under the same rule would spread the problem. `BIP102-D2` and `BIP102-D4` remove the cause instead, so the reservation is no longer needed.

---

## 2. Proposed Design

### 2.1 `BIP102-D1`: Lex the 11 names as identifiers

- Remove `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `tuple`, `tensor`, `range`, and `exception` from hard keyword tables across:
  - `babble-core`: `TokenKind`, `AstLexer`, `AstParser`, `TypeParser`, `PatternParser`
  - `babble-syntax`: `babble/syntax/{token.ba, parser.ba, parser_bounds.ba}`, `babble/types/{checker.ba, check_decls.ba, env.ba, hygiene.ba}`
  - `formal/`: `BabbleFormal/Core/Lexer.lean`, and any case of `Parser.lean` that expects one of these names as a keyword token
  - `docs/GRAMMAR.md`: move the names to the contextual words
- The 13 built-in names of §1.1 are listed once per front end, and every rule below reads that list.

### 2.2 `BIP102-D2`: Variables shadow expressions, never types

- **Expression position:** `list(...)`, `list of T (...)`, `map(...)`, `entry(k, v)`, `array of T (...)`, `tensor of (...)` and `exception(...)` parse as ordinary identifier / `of` type-application / call expressions. An ordinary binding in scope wins (after `def list = 42`, `list` is the variable); otherwise the name is the built-in factory. As for every other name, a binding covers its whole scope, so `list(1)` above `def list = 42` in the same block is an error, not the factory. `range` has no factory (ranges are written `a..b`), so an unshadowed `range` in expression position stays an error.
- **Type position:** a bare built-in name (`list`, `list of T`, `list? of T`, `range of T`) is always the built-in type, whatever is in scope. Type position covers annotations, type arguments, `implements`, `extends`, `is`, `as`, and the heads of `case is` patterns.
- **Qualified type names:** the rule covers a bare name only. In `slice.Foo`, `slice` is resolved as a value, so `def slice = import("slice.ba")` followed by `s: slice.Foo` keeps working.
- **Declarations:** `def entry = ...`, `var range = ...`, `fn (map: map of (string, int))`, `for entry in m.entrySet() do (...)` and `catch` bindings all parse and type-check.
- **Class members** do not shadow: a bare name never resolves to a member of the enclosing class, so a class with a `set` method can still call `set(...)`.
- **One resolution:** the front end decides whether a name is the binding or the built-in, and every backend reads that decision. The interpreter must not repeat the lookup by name at run time, as `InterpreterFlagSetOps.resolveBareSelector` does for `flagset` today.
- **Diagnostics:** when a shadowed built-in name is called or applied with `of` and the binding does not support it, the error adds a note that points at the binding that hides the factory.

### 2.3 `BIP102-D3`: Non-goals

- Primitive scalar keywords (`int`, `long`, `double`, `bool`, `string`, etc.), `any`, `void`, and control-flow/declaration keywords (`def`, `var`, `fn`, `class`, `type`, `match`, `if`, `for`, `while`, `return`) stay reserved.
- The other contextual words (`io`, `dim`, `send`, `sync`, ...) and the prelude interfaces (`Iterable`, `Comparable`, ...) keep their current rules.

### 2.4 `BIP102-D4`: Built-in names cannot be redefined as types

`BIP102-D2` makes a user type named `list` unreachable by its bare name, so declaring one is an error at the declaration instead of a surprise at the first use. It covers:

- type parameters: `def f of list = ...`;
- `def` bindings, exported or not, whose value is a class, a record, an interface, an enum, a type alias (`type ...`), or a name for one of them: `def list = class (...)`.

An import is a value, so `def list = import("list.ba")` is allowed. Members of classes and other bodies are always reached through `.`, so they are not restricted (`BIP069-D10`).

The rule applies to all 13 names. `slice` and `flagset` can name a class, an alias or a type parameter today, and no longer will.

### 2.5 `BIP102-D5`: What breaks

|                                                      Program                                                       |                  Today                  |                     After                     |
|--------------------------------------------------------------------------------------------------------------------|-----------------------------------------|-----------------------------------------------|
| A class, alias or type parameter named `slice` or `flagset`, or an exported type with any of the 11 reserved names | Accepted                                | Error (`BIP102-D4`)                           |
| A module with `export def map = ...` that also calls the bare factory `map(...)`                                   | The factory, because `map` is a keyword | The export, because it is an ordinary binding |

The second case can change meaning rather than fail, because `export def` already accepts keyword names. `std/func`, `std/parallel` and its JVM overlay each export a `map`, and none of them calls the bare factory. `BIP102-P1` repeats this check over the whole repository when it lands. Both changes are made outright, with no compatibility flag.

---

## 3. Planned Phases

- **`BIP102-P1` (Front end & `babble-core`):** Demote the 11 tokens in `TokenKind`/`AstLexer`/`AstParser`/`TypeParser`/`PatternParser`, wire prelude factory dispatch in `BlockScopes`/`ExpressionTyper`/`TypedTreeEmitter`/`TypedCallAndPatternEmitter`/`CollectionLookupChecker`/`Narrowing`/`Interpreter`, apply the type-position rule to all 13 names in `TypeAnnotations` and `MatchTyper`, add the `BIP102-D4` diagnostic, and verify that existing programs behave as before.
- **`BIP102-P2` (Self-hosted `babble-syntax`, `babblebabble`, formatter & Lean 4):** Update the `babble-syntax` lexer/parser/formatter/type-checker, name resolution in `examples/babblebabble`, `formal/BabbleFormal/Core/`, and `docs/GRAMMAR.md`.
- **`BIP102-P3` (Specs & docs):** Add `.batest.md` specs under `syntax/`, on every engine that supports them, covering:
  - a local, a parameter and a `for` variable for each of the 13 names, next to an annotation that uses the built-in type of the same name;
  - unshadowed factory calls, `of` type applications and patterns;
  - `is`, `as` and `case is` under a shadowing variable;
  - a qualified type through an import (`slice.Foo`);
  - a class member and an export with a built-in name;
  - the `BIP102-D4` errors.

  Replace the spec that expects `Keyword 'list' cannot be used as a local variable name` (`primitives/string_and_char_escapes.batest.md`), and update the explanation of `E0126` and the `babble-language` skill.
