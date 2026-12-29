# BIP082: Type-Safe Unboxed Bitflags (`flagset of E`)

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 082                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Date**          | 2026-12-23                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Status**        | Implemented (`BIP082-D1`–`BIP082-D5` settled; `BIP082-Q1`–`BIP082-Q4` resolved; `BIP082-I1`–`BIP082-I3` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Depends on**    | Enumerations ([bip056_enums.md](bip056_enums.md)), pattern matching & `in` membership ([bip038_pattern-matching.md](bip038_pattern-matching.md)), 2×3 capabilities & `TypedTree` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), null-coalescing `otherwise` ([bip081_null-coalescing-otherwise-operator.md](bip081_null-coalescing-otherwise-operator.md)), and the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md))                                                               |
| **Amends**        | Enumerations ([bip056_enums.md](bip056_enums.md)) and grammar consistency ([bip069_grammar-consistency-and-readability.md](bip069_grammar-consistency-and-readability.md))                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Scope**         | A zero-allocation, strictly immutable, statically type-checked bitmask value type `flagset of E` over any Babble `enum` `E` with `<= 64` canonical constants, compiling to a single unboxed `int` or `long` on JVM and WebAssembly 3.0, with type-inferred `flagset(...)` construction, set/bitwise operators (`\|`, `&`, `^`, `~`, `\|=`, `&=`, `^=`), `e in fs` membership (`BIP038`), zero-allocation `for e in fs` bit-scan loops, and `nothrow` wire-format bit bridging (`fromBits` / `fromBitsTruncating`) for game engines (`examples/doom`), binary codecs (`babble-zstd`), and system APIs (`std/io`). |
| **Compatibility** | Purely additive (`flagset` as a contextual keyword, usable as an identifier and member name). Zero heap allocation; deeply immutable (`const shared`, `Send & Sync`); full 11-engine parity (`BIP067`).                                                                                                                                                                                                                                                                                                                                                                                                          |

---

## 1. Motivation

Babble `enum`s (`BIP056`) provide sound nominal single-choice values, but real systems and game codebases frequently store **combinations of flags** in compact bitmasks. Reviewing [`examples/doom/`](../../../examples/doom/) (`BIP080`) surfaced four separate untyped bitmask or boolean-array flag families:

- [`examples/doom/play/types.ba`](../../../examples/doom/play/types.ba): 9 linedef flags (`ML_BLOCKING = 1`, `ML_TWOSIDED = 4`, …, `ML_MAPPED = 256`), 6 key flags (`KEY_BLUE_CARD = 1`, …, `KEY_RED_SKULL = 32`), and `Player.weapons: mut array of bool` (8 weapons stored as a heap-allocated `boolean[8]`).
- [`examples/doom/doom_wasm.ba`](../../../examples/doom/doom_wasm.ba): launch configuration bitmask (`1=startImmediately`, `2=godMode`, `4=allWeapons`, `8=noMonsters`).
- [`examples/doom/play/save.ba`](../../../examples/doom/play/save.ba): serialized actor state flags (`1=alive`, `2=removed`, `4=solid`, `8=shootable`).

Using raw `int` constants loses all static type safety—`(ld.flags & t.KEY_RED_CARD) != 0` compiles silently—while `set of LineFlag` allocates a hash set on the heap, which is unacceptable in 35 Hz inner loops and binary codecs (`examples/doom`, `babble-zstd`, `std/io`). Conversely, arbitrary integer membership tables with `> 64` non-enum values (such as the 141 linedef special numbers tested in `examples/doom/play/specials.ba`) belong in `std/collections.BitSet` (paired with `BitSet.of(...)` in [BIP083](bip083_stdlib-ergonomics-and-dogfood-lifting.md)) rather than `flagset of E`.

---

## 2. Settled Design Decisions

### 2.1 `BIP082-D1`: Strictly Immutable Unboxed `flagset of E` & Smart Bit-Position Mapping (`BIP082-Q1`, `BIP082-Q4`)

- `flagset of E` is a core, **strictly immutable value type** (`ModalKindTable.isDeeplyImmutable = true`, `const shared`, `Send & Sync`, value equality `==`, zero `mut flagset` boxed container) parameterized by any concrete Babble `enum` `E` with `<= 64` canonical constants.
- `flagset` is a contextual keyword (usable as an identifier and member name, matching `io` and `BIP078`'s `slice`).
- **Smart bit-position mapping & unboxed width:**
  - **Symbolic `enum`** (`<= 64` canonical constants): constant `e` occupies bit `1 << e.ordinal`. Lowers to unboxed `int` (`I` / `i32`) when `N <= 32`, or unboxed `long` (`J` / `i64`) when `33 <= N <= 64`.
  - **Power-of-two `enum of int` or `enum of long`:** When every canonical constant's backing value is a distinct single-bit power of two (`v != 0 && (v & (v - 1)) == 0`, including bit 31 `0x8000_0000` on `int` and bit 63 on `long`), constant `e` occupies its exact backing bit `e.value`, supporting sparse wire/OS bitmasks (e.g., POSIX `O_CREAT = 0x40`, `O_TRUNC = 0x200`) with zero padding constants or bit-shuffling. Backing width matches `int` vs. `long`.
  - Any `enum of T` whose backing type is not `int`/`long` or whose constants are not single-bit powers of two (or any enum with `> 64` canonical constants) is rejected at compile time with a diagnostic.
- **Boxing:** the raw `int`/`long` bits do not say which `E` they belong to. A flagset that reaches a place without the static type `flagset of E` (`any`, a type parameter, a `?.` read, a function value or an interface bridge) is boxed as a flagset that carries `E`, never as an `int` or `long`, and is unboxed when it gets back to a `flagset of E`. Typed signatures (`FunctionSignature.flagSets`, `HirParam.flagSet`) carry `E` to the call sites, bootstraps and bridges that do this on the JVM and Wasm.

### 2.2 `BIP082-D2`: Type-Inferred `flagset(...)` Construction, Operators & `BIP038` Membership (`BIP082-Q3`, `BIP082-Q4`)

```babble
export def LineFlag = enum (
    def BLOCKING
    def BLOCK_MONSTERS
    def TWO_SIDED
    def DONT_PEG_TOP
    def DONT_PEG_BOTTOM
    def SECRET
    def SOUND_BLOCK
    def DONT_DRAW
    def MAPPED
)

def empty = flagset of LineFlag ()                           # or `(flagset of LineFlag).empty`
def wall = flagset(LineFlag.BLOCKING, LineFlag.TWO_SIDED)    # type-inferred `flagset of LineFlag`
var flags = wall | LineFlag.SOUND_BLOCK                      # `flagset | E` -> `flagset`
flags |= LineFlag.MAPPED                                     # compound update on `var`
flags = flags.without(LineFlag.TWO_SIDED)                    # or `flags &= ~flagset(LineFlag.TWO_SIDED)`

if LineFlag.SOUND_BLOCK in flags then ( ... )                # single `(mask & bit) != 0` instruction!
if KeyFlag.RED_CARD in flags then ( ... )                    # compile-time type error!
```

- **Factories:** `flagset(e1, e2, ...)` (type-inferred from arguments, matching `list(...)`/`set(...)`), `flagset of E ()` / `(flagset of E).empty`, `(flagset of E).all`, `(flagset of E).of(e1, e2, ...)`.
- **No `e1 | e2` on raw `enum` constants (`BIP082-Q3`):** Bitwise `|`, `&`, `^` apply to `flagset of E` with `flagset of E` (or a single `E` operand, plus `|=`, `&=`, `^=` on `var` bindings), never to two bare enum constants. This keeps `|` off non-flag enums and prevents silent mistyping of `case MobjKind.IMP | MobjKind.DEMON` instead of `BIP069`'s `or` pattern in `match`.
- **Operations:**
  - `e in fs` / `e not in fs` (`BIP038` membership), `fs.has(e)`, `fs.hasAll(other)`, `fs.hasAny(other)`.
  - Set algebra: `a | b`, `a & b`, `a ^ b`, `~a` (complement masked to `ALL_MASK`), `a.with(e)`, `a.without(e)`, `a.isEmpty()`, `a.size()` (`Integer.bitCount` / `i32.popcnt` with static `BIP047` bounds `0..N`).
  - Zero-allocation iteration: `for e in fs do (...)` scans set bits via `trailingZeros` (`i32.ctz` / `i64.ctz`) and `m &= m - 1` (indexing `E.values()` directly for dense symbolic enums, or a small constant bit-index table for sparse `enum of int`/`long`).

### 2.3 `BIP082-D3`: `nothrow` Strict & Truncating Wire-Format Conversion (`BIP082-Q2`)

Consistent with `BIP056`'s `E.fromValue(v): E?`, `BIP028`/`BIP051-D8` (`nothrow` parse APIs), and `BIP081` (`otherwise`):

- `fs.bits`: read-only `int` (or `long`) raw bitmask.
- `(flagset of E).fromBits(raw): (flagset of E)?` (`nothrow` strict): returns `null` if `(raw & ~ALL_MASK) != 0` (composing directly with `otherwise` in strict protocols like RFC 8878 `babble-zstd`).
- `(flagset of E).fromBitsTruncating(raw): flagset of E` (`nothrow` masking): masks `raw & ALL_MASK` (for tolerant formats like Doom WAD linedef flags with Boom extended bits).

```babble
# Strict Zstd header decode:
def zFlags = (flagset of ZstdHeaderFlag).fromBits(rawByte) otherwise (
    throw exception("Reserved bits set in Zstd frame header")
)
# Tolerant Doom WAD decode:
def lineFlags = (flagset of LineFlag).fromBitsTruncating(data.getU16LE(p + 4))
```

### 2.4 `BIP082-D4`: Distinct Nominal Typing & Optimizer Integration

- `flagset of LineFlag` and `flagset of KeyFlag` are distinct nominal types and never implicitly convert to or from `int`/`long` or each other.
- Constant `flagset` expressions fold to a single integer constant in `HirConstFolder` / `HirSccpPass` (`BIP076-D2` module constant folding applies automatically), and `fs.size()` carries static `BIP047` bounds `0..N`.

### 2.5 `BIP082-D5`: Full Eleven-Engine Parity (`BIP067`)

- Implemented identically across `Interpreter`, JVM (`int`/`long` primitives with `iand`/`ior`/`ixor`/`Integer.bitCount`/`numberOfTrailingZeros`), WebAssembly 3.0 (`i32`/`i64` with `i32.popcnt`/`i32.ctz`), `examples/babblebabble`, and Lean 4 `BabbleFormal/Core`.

---

## 3. Settled Questions

|  Question   |         Decision         |                                                              Resolution                                                               |
|-------------|--------------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| `BIP082-Q1` | `BIP082-D1`              | Smart mapping: `1 << e.ordinal` on symbolic `enum`; exact `e.value` on single-bit power-of-two `enum of int`/`long` (incl. sign bit). |
| `BIP082-Q2` | `BIP082-D3`              | `nothrow` strict `fromBits(raw): (flagset of E)?` + `nothrow` masking `fromBitsTruncating(raw): flagset of E`.                        |
| `BIP082-Q3` | `BIP082-D2`              | Type-inferred `flagset(e1, e2, ...)` + `fs \| e` / `fs \|= e` on flagsets; no `e1 \| e2` on raw enum constants.                       |
| `BIP082-Q4` | `BIP082-D1`, `BIP082-D2` | Strictly immutable unboxed value type (`const shared`, `Send & Sync`), mutated in `var` slots via `\|=`, `&=`, `^=`.                  |

---

## 4. Implemented Phases

- **`BIP082-I1` — Front end & typing:** Contextual `flagset` in `Babble.g4`/`babblebabble`/Lean 4, `Type.FlagSet(Type.Instance enumType)`, `<= 64` constant & single-bit power-of-two validation, `ModalKindTable` deeply immutable (`Send & Sync`), `flagset(...)` type inference, `BIP038` `in`/`not in`, bitwise/compound ops, `fromBits`/`fromBitsTruncating`, and `TypedModuleSummary`.
- **`BIP082-I2` — Lowering & optimizer:** Unboxed `int`/`long` lowering in `Interpreter`, `HirBuilder`/JVM, WebAssembly 3.0, and `babblebabble`, zero-allocation `for e in fs` bit-scan lowering (dense & sparse), constant folding, `BIP047` `size()` bounds, and `.batest.md` positive + `BIP032` soundness suites.
- **`BIP082-I3` — Dogfood:** Migrate `examples/doom` (`LineFlag`, `KeyFlag`, `Player.weapons: flagset of WeaponKind`, launch & save actor flags), `babble-zstd` (RFC 8878 frame-header descriptor flags), and `std/io` open flags to `flagset of E` (keeping `> 64`-entry integer membership sets like Doom's 141 line specials on `std/collections.BitSet`), and verify the full 11-engine CI gate (`BIP067`).
