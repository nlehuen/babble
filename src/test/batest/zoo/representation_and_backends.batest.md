# BIP045 zoo: Enclosure 9 — Representation, Lowering & Backend Optimizations

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §11 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

## Z9.1 — Unboxed Primitive Lowering & `$spec` Specialized Entry Points

*Level: `-O0`, `-O1`, `-O2` | Targets: JVM, Wasm | Component: `HirBuilder.java`, `HirEmitter.java`, `WasmFuncEmitter.java`*

Every non-nullable core scalar (`byte`, `short`, `int`, `long`, `float`, `double`, `bool`, `char`) stays strictly unboxed across locals, fields, `array of T`, closure cells (`IntCell`..`CharCell`), arithmetic, comparisons, and direct calls via specialized `$spec` entry points.

> *Soundness boundary:* Boxing occurs only when a scalar crosses into a nullable (`int?`), union (`int | string`), `any`, or generic Java `Object` slot (`list of int` on JVM).

```babble
;; Written with static scalar types:
def lerp = fn (a: double, b: double, t: double): double -> (
    a + (b - a) * t
)
def mid = lerp(1.0, 5.0, 0.5)
```

```babble
;; babble equivalent top-level
def lerp = fn (a: double, b: double, t: double): double -> (
    a + (b - a) * t
)

;; Executes directly on raw unboxed doubles from call site to return:
;; zero Double wrapper allocation, zero Object[] argument array, zero runtime type check
def mid = lerp(1.0, 5.0, 0.5)
```

## Z9.2 — Allocation-Free Counted Range Loops & Inline Range Deforestation

*Level: `-O0`+ (counted loops), `-O1`+ (`.contains`/accessors) | Targets: JVM, Wasm | Component: `HirBuilder.java`, `LoopEmitter.java`, `HirConstFolder.java`*

Two cooperative range optimizations eliminate `Range` and `Iterator` objects completely:
1. `for i in lo..hi` / `lo..<hi` (including `.step(k)` and `.reversed()`) lowers directly to an unboxed primitive counter loop.
2. At `-O1`+, `(lo..hi).contains(x)` (including `.reversed()` and constant `.step(k)`), `.start()`, `.end()`, `.inclusive()`, and `.isEmpty()` deforest into inline scalar comparisons!

> *Soundness boundary:* `.contains(x)` deforests only when `lo`, `hi`, and `x` are cheap pure leaves (constants or locals) so no subexpression is ever duplicated, and stepped deforestation checks that `hi - lo` cannot overflow.

```babble
def countEven = fn (n: int): int -> (
    var count = 0
    for i in 0..<n then (
        if (0..100).step(2).contains(i) then (count += 1)
    )
    count
)
```

```hir
;; hir -O2 fn=countEven
fn countEven (n:int) -> int {nothrow unique}
  (def count 0:int)
  (block
    (def $min#0 (if (<:bool var(n) 101:int) var(n) 101:int))
    (for-range i ..< 0:int var($min#0)
      (block
        (if (==:bool (mod:int var(i) 2:int) 0:int) (box (set count += 1:int))))))
  var(count)
```

## Z9.2 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def countEven = fn (n: int): int -> (
    var count = 0
    var i = 0
    while i < n then (
        if 0 <= i and i <= 100 and (i - 0) mod 2 == 0 then (count += 1)
        i += 1
    )
    count
)
```

## Z9.3 — Power-of-Two & Non-Negative Floored `mod` / `//` Strength Reduction

*Level: `-O0`, `-O1`, `-O2` | Targets: JVM, Wasm | Component: `JvmOpEmitter.java`, `LoopEmitter.java`, `WasmCoreEmitter.java`*

Replaces general floored `mod` and `//` calls (`Math.floorMod` / `Math.floorDiv`) with fast single-instruction hardware ops whenever possible:
- Positive power-of-two divisor $2^k$: `x mod 8` uses a bitmask (`x & 7`) and `x // 8` uses an arithmetic right shift (`x >> 3`), which are exact for **all** signed `int`/`long` values including negatives!
- Non-negative dividend (e.g., `0..<n` loop index, `arr.size()`, `s.length()`, or `def k = 0`): `x mod c` and `x // c` with positive constant `c` use direct hardware remainder/division without negative-sign adjustment.

> *Soundness boundary:* Non-negative tracking clears immediately if a loop variable is reassigned inside the loop body; arbitrary signed dividends with non-power-of-two divisors always use exact floored semantics.

```babble
def bucket = fn (n: int): int -> (
    var acc = 0
    for i in 0..<n then (
        acc += (i mod 8) + (i // 8) + (i mod 10)
    )
    acc
)
```

```babble
;; babble equivalent fn=bucket
def bucket = fn (n: int): int -> (
    var acc = 0
    for i in 0..<n then (
        ;; i mod 8 -> single bitmask; i // 8 -> single right shift;
        ;; i mod 10 -> direct unsigned-safe remainder (since i >= 0) — zero Math.floor* calls
        acc += (i mod 8) + (i // 8) + (i mod 10)
    )
    acc
)
```

## Z9.4 — Constant-Space Self Tail-Call Elimination (TCE)

*Level: `-O0`, `-O1`, `-O2` (and Interpreter) | Targets: JVM, Wasm, Interpreter | Component: `TailCalls.java`, `CallEmitter.java`, `WasmCallEmitter.java`*

Rewrites self-recursive calls in strict tail position into a parameter reassignment and jump back to function entry on JVM (and `return_call` on WebAssembly 3.0), executing arbitrarily deep tail recursion in $O(1)$ stack space.

> *Soundness boundary:* All tail-call arguments are evaluated before any parameter is overwritten (preventing order-of-evaluation clobbering); calls inside `try` with an active `catch` or `finally` are not in tail position.

```babble
def sumTo = fn (n: int, acc: int): int -> (
    if n <= 0 then (acc) else (sumTo(n - 1, acc + n))
)
```

```hir
;; hir -O2 fn=sumTo
fn sumTo (n:int, acc:int) -> int {nothrow}
  (if (<=:bool var(n) 0:int) var(acc) (tail-call sumTo (-:int var(n) 1:int) (+:int var(acc) var(n))))
```

## Z9.4 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def sumTo = fn (n: int, acc: int): int -> (
    var curN = n
    var curAcc = acc
    while curN > 0 then (
        def nextN = curN - 1
        def nextAcc = curAcc + curN
        curN = nextN
        curAcc = nextAcc
    )
    curAcc
)
```

## Z9.5 — Immutable `def` Value Capture, `ACC_FINAL` Fields & TDZ-Free Reads

*Level: `-O0`+ (`def` capture, `ACC_FINAL`, TDZ-free reads), `-O1`+ (self-class & `NameCache`) | Targets: JVM, Wasm | Component: `HirNameInitAnalysis.java`, `ClassGen.java`, `Bootstrap.java`, `WasmVarAndDefEmitter.java`*

Immutability of `def` (`BIP034`) and definite single assignment in `init` (`BIP040`) unlock four representation wins:
1. **By-value closure capture:** capturing a definitely-initialized `def` local stores its raw value directly in the closure — zero heap `Cell` box!
2. **`ACC_FINAL` / immutable WasmGC fields:** all header and `init`-assigned `def` fields become final with zero `$defined` initialization-bitmask checks.
3. **TDZ-free top-level reads & constant folding:** `HirNameInitAnalysis` proves top-level `def`s are initialized before use, skipping `Undefined` checks (constant-folded via `NameCache` `MethodHandles.constant` on JVM, or inlined constants / unboxed globals on Wasm).
4. **Self-class shortcut (`-O1`+):** reading `Point` inside a method of `Point` reads the receiver's own class pointer directly instead of performing a namespace lookup.

> *Soundness boundary:* Mutable `var` captures and forward/self-recursive captures retain `Cell` indirection; top-level reads before initialization still raise `Name used before definition`.

```babble
def PI = 3.141592653589793

def makeScaler = fn (scale: double): fn (double): double -> (
    ;; `scale` is immutable `def` -> captured by value (no DoubleCell allocation)
    ;; `PI` is definitely-initialized top-level `def` -> constant-folded, no TDZ check
    fn (x: double): double -> (x * scale * PI)
)
```

```babble
;; babble equivalent fn=makeScaler
def PI = 3.141592653589793

def makeScaler = fn (scale: double): fn (double): double -> (
    ;; Closure stores raw `scale: double` directly and reads cached constant `PI`
    fn (x: double): double -> (x * scale * 3.141592653589793)
)
```

## Z9.6 — Static Dispatch, `fastRecord`, Jump Tables, Devirtualization & Inline Caches

*Level: `-O0`+ (`-O1`+ for `NameCache`) | Targets: JVM, Wasm | Component: `CallEmitter.java`, `MatchEmitter.java`, `WasmMemberEmitter.java`, `Bootstrap.java`*

Replaces dynamic lookup with the tightest dispatch mechanism the static types allow:
- **Direct calls & fields:** statically typed Babble functions, class/record fields & methods, Babble/Java interfaces, arrays, and module exports emit direct field/call ops (and `fastRecord`s omit per-instance method fields and use a direct `$new` factory).
- **`match` jump tables:** contiguous runs of `>= 3` integer, `char`, enum, or string constant cases compile to $O(1)$ jump tables (`TABLESWITCH` / `LOOKUPSWITCH` / hash-switch on JVM; `br_table` on Wasm 3.0) rather than linear `if`/`else` chains.
- **Closed-world single-implementer devirtualization (Wasm 3.0):** when an interface has exactly one implementing class across the linked program, `shape.area()` lowers directly to a static call to that class's method!
- **Proxy-free Java SAMs & 4-entry inline caches (JVM):** Java functional interfaces use cached `LambdaMetafactory` adapters instead of `Proxy`, and remaining dynamic sites use 4-entry polymorphic inline caches (`CallCache`/`SelectCache`/`NameCache`) with `MethodHandles.constant` folding for final exports and static `def`s.

> *Soundness boundary:* Jump-table runs stop before any guarded or variable-binding arm; single-implementer devirtualization applies only in closed-world whole-program Wasm linking, never on open JVM classloaders.

```babble
def Shape = interface (
    def area: fn (): double
)
def Circle = record (r: double) implements Shape (
    def area = fn (): double -> (3.141592653589793 * this.r * this.r)
)

def dayType = fn (d: int): string -> (
    match d
        case 1 | 2 | 3 | 4 | 5 then ("weekday")
        case 6 | 7 then ("weekend")
        else ("invalid")
)

;; In a closed-world Wasm program where Circle is the sole Shape:
def measure = fn (s: Shape): double -> (s.area())
```

## Z9.6 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def Shape = interface (
    def area: fn (): double
)

def Circle = record (r: double) implements Shape (
    def area = fn (): double -> (3.141592653589793 * this.r * this.r)
)

def dayType = fn (d: int): string -> (
    match d
        case 1 | 2 | 3 | 4 | 5 then ("weekday")
        case 6 | 7 then ("weekend")
        else ("invalid")
)

;; In a closed-world Wasm program where Circle is the sole Shape:

;; `dayType` dispatches in O(1) via an indexed jump table (not 7 sequential comparisons).
;; `measure` in Wasm calls Circle's `area` directly without any interface-table lookup:
def measure = fn (s: Circle): double -> (s.area())
```

## Z9.7 — Live-Range Slot Coloring, Dead-Result Suppression & AOT Tree-Shaking

*Level: `-O0`+ (dead-result suppression, null branches), `-O1`+ (slot coloring), `babblec` / `-wasm-opt` | Targets: JVM, Wasm | Component: `HirSlotAllocator.java`, `ControlAndOpEmitter.java`, `RuntimeShaker.java`*

Shrinks frame size, bytecode footprint, and AOT artifact size without altering observable behavior:
- **Live-range slot coloring (`-O1`+, JVM):** greedily reuses local variable slots across non-overlapping variable lifetimes of the same JVM category (`int`/`float`/`long`/`double`/`ref`).
- **Statement-position dead-result suppression & null-branch lowering (`-O0`+, JVM):** assignments and `if` blocks in statement position skip pushing unused results, and `x == null` / `x != null` emit single null-branch instructions.
- **AOT runtime tree-shaking (`babblec`):** generates a minimal `babble/$Implicits` containing only referenced built-ins, strips unreachable runtime classes from the jar, and strips `LocalVariableTable`s unless `-dbg` is passed. On WebAssembly, `-wasm-opt` optionally runs Binaryen `wasm-opt -O3`.

> *Soundness boundary:* Parameters, captured/cell variables, potentially undefined locals, and locals live across `try` exception edges are pinned to dedicated slots and never colored together; programs with dynamic `import(expr)` keep the full runtime in `babblec` jars.

```babble
def staged = fn (x: int): int -> (
    def a = x + 1
    def b = a * 2  ;; `a` is dead after this line
    def c = b + 3  ;; `b` is dead after this line
    c
)
```

## Z9.7 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def staged = fn (x: int): int -> (
    ;; `a`, `b`, and `c` have disjoint lifetimes and share a single local slot:
    var slot = x + 1
    slot = slot * 2
    slot = slot + 3
    slot
)
```

## Z9.8 — Bounds-Driven Array BCE, Inline `div_u`/`rem_u` & `validateStep` Elision

*Level: `-O2` | Targets: JVM, Wasm | Component: `HirSccpPass.java`, `WasmArrayOpsGen.java`, `WasmFuncEmitter.java`, `JvmOpEmitter.java`, `LoopEmitter.java`*

Turns compiler-inferred scalar bounds (`BIP047`) directly into tighter machine instructions on both backends:
- **Array bounds-check & negative-size check elision (Wasm 3.0):** when `0 <= i < a.size()` is proven (from `for i in 0..<a.size()`, `while i < a.size()`, `k mod a.size()`, or constant array size), emits direct WasmGC `array.get`/`array.set` with zero `call $arr_check_bounds`; `array(n)` with proven `n >= 0` skips `call $arr_check_neg`.
- **Inline unsigned/direct division & modulo (JVM & Wasm 3.0):** when `x >= 0` and `d > 0` (even for non-constant `d`), emits `IDIV`/`IREM` (`LDIV`/`LREM`) on JVM and `i32.div_u`/`i32.rem_u` (`i64.div_u`/`i64.rem_u`) on Wasm 3.0 instead of calling `Math.floorDiv`/`$floor_div_int`.
- **Counted-range `validateStep` elision (JVM & Wasm 3.0):** when a loop step is proven `>= 1`, skips `Range.validateStep` / `$range_validate_step_*`.

> *Soundness boundary:* Any unproved upper bound (`a.get(a.size())`), negative index, or possibly-zero/negative divisor or step retains the exact runtime bounds/division/step check.

```babble
def sumScaled = fn (a: array of int, d: int): int -> (
    if d <= 0 then (return 0)
    var s = 0
    for i in 0..<a.size() then (
        s += a.get(i) + (i // d)
    )
    s
)
```

## Z9.8 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def sumScaled = fn (a: array of int, d: int): int -> (
    if d <= 0 then (return 0)
    var s = 0
    ;; `0 <= i < a.size()` elides Wasm `$arr_check_bounds`; `i >= 0` & `d >= 1` lowers `//` to `IDIV` / `i32.div_u`:
    for i in 0..<a.size() then (
        s += a.get(i) + (i // d)
    )
    s
)
```
