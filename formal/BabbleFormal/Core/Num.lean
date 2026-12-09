/-
  BabbleFormal.Core.Num
  Babble's integral arithmetic (`int` = 32-bit, `long` = 64-bit two's complement) modelled on
  mathematical integers (`BIP046-P3` executable core, `BIP046-P2` arithmetic laws).

  Values are kept as `Int` normalized into the signed range of their width, and every operation
  wraps its exact result with `wrap`, exactly as `org.babblelang.runtime.jvm.Operators` does with
  Java's `int`/`long` arithmetic: `+ - * << >> >>> & | ^ ~`, unary `-`, and the floored `//` and
  `mod` of `Math.floorDiv`/`Math.floorMod`. Working on `Int` (instead of `BitVec`) keeps every law
  below provable with `omega` and core `Int` lemmas, with no `bv_decide` (whose LRAT checker would
  pull in `Lean.ofReduceBool`).
-/

namespace BabbleFormal.Core

/-- The two integral widths of Babble's core: `int` (32 bits) and `long` (64 bits). -/
inductive IntKind where
  | i32
  | i64
  deriving DecidableEq, Repr, Inhabited

namespace IntKind

/-- Width in bits. -/
def bits : IntKind → Nat
  | .i32 => 32
  | .i64 => 64

/-- `2 ^ bits`, as a literal so that `omega` can reason about `% modulus`. -/
def modulus : IntKind → Int
  | .i32 => 4294967296
  | .i64 => 18446744073709551616

/-- `2 ^ (bits - 1)`: the magnitude of the smallest value. -/
def half : IntKind → Int
  | .i32 => 2147483648
  | .i64 => 9223372036854775808

/-- The wider of two kinds: `int op long` is computed as `long` (binary numeric promotion). -/
def join : IntKind → IntKind → IntKind
  | .i32, .i32 => .i32
  | _, _ => .i64

end IntKind

/-- Whether `x` is a value of kind `k`: `-2^(bits-1) ≤ x < 2^(bits-1)`. -/
def InRange (k : IntKind) (x : Int) : Prop := -k.half ≤ x ∧ x < k.half

instance (k : IntKind) (x : Int) : Decidable (InRange k x) := by
  unfold InRange; exact inferInstance

/-- Two's complement wrap-around of an exact result into the signed range of `k`. -/
def wrap (k : IntKind) (x : Int) : Int := (x + k.half) % k.modulus - k.half

/-- The unsigned (`0 ≤ u < 2^bits`) bit pattern of `x`. -/
def toUnsigned (k : IntKind) (x : Int) : Nat := (x % k.modulus).toNat

/-- Java masks a shift distance to its low 5 (`int`) or 6 (`long`) bits. -/
def shiftDistance (k : IntKind) (s : Int) : Nat := (s % (k.bits : Int)).toNat

namespace Int'

/-- `a + b`. -/
def add (k : IntKind) (a b : Int) : Int := wrap k (a + b)
/-- `a - b`. -/
def sub (k : IntKind) (a b : Int) : Int := wrap k (a - b)
/-- `a * b`. -/
def mul (k : IntKind) (a b : Int) : Int := wrap k (a * b)
/-- `-a` (`-MIN_VALUE == MIN_VALUE`). -/
def neg (k : IntKind) (a : Int) : Int := wrap k (-a)
/-- `~a`. -/
def bitNot (k : IntKind) (a : Int) : Int := wrap k (-a - 1)

/-- `a // b` (`Math.floorDiv`); `none` is Java's `ArithmeticException: / by zero`. -/
def floorDiv (k : IntKind) (a b : Int) : Option Int :=
  if b = 0 then none else some (wrap k (Int.fdiv a b))

/-- `a mod b` (`Math.floorMod`); `none` is Java's `ArithmeticException: / by zero`. -/
def floorMod (k : IntKind) (a b : Int) : Option Int :=
  if b = 0 then none else some (wrap k (Int.fmod a b))

/-- `a & b`. -/
def bitAnd (k : IntKind) (a b : Int) : Int :=
  wrap k (Int.ofNat (toUnsigned k a &&& toUnsigned k b))
/-- `a | b`. -/
def bitOr (k : IntKind) (a b : Int) : Int :=
  wrap k (Int.ofNat (toUnsigned k a ||| toUnsigned k b))
/-- `a ^ b`. -/
def bitXor (k : IntKind) (a b : Int) : Int :=
  wrap k (Int.ofNat (toUnsigned k a ^^^ toUnsigned k b))

/-- `a << s`. -/
def shl (k : IntKind) (a s : Int) : Int := wrap k (a * 2 ^ shiftDistance k s)
/-- `a >> s`: arithmetic (sign-propagating) shift, i.e. floored division by a power of two. -/
def shr (k : IntKind) (a s : Int) : Int := wrap k (Int.fdiv a (2 ^ shiftDistance k s))
/-- `a >>> s`: logical (zero-filling) shift of the unsigned bit pattern. -/
def ushr (k : IntKind) (a s : Int) : Int :=
  wrap k (Int.ofNat (toUnsigned k a / 2 ^ shiftDistance k s))

end Int'

/-! ## Laws

Every law below is checked by the Lean kernel (no `sorry`, no custom axiom). Together they say
that Babble's `int`/`long` arithmetic is arithmetic modulo `2^bits` read back in the signed range,
which is what licenses the optimizer's reassociation and strength-reduction rewrites
(`BIP046-P2`).
-/

theorem modulus_eq_two_half (k : IntKind) : k.modulus = 2 * k.half := by
  cases k <;> rfl

theorem half_pos (k : IntKind) : 0 < k.half := by
  cases k <;> decide

/-- Every wrapped value is a value of its kind. -/
theorem wrap_inRange (k : IntKind) (x : Int) : InRange k (wrap k x) := by
  unfold InRange wrap
  cases k <;> simp only [IntKind.half, IntKind.modulus] <;> omega

/-- Wrapping a value already in range is the identity. -/
theorem wrap_of_inRange {k : IntKind} {x : Int} (h : InRange k x) : wrap k x = x := by
  unfold InRange at h
  unfold wrap
  cases k <;> simp only [IntKind.half, IntKind.modulus] at * <;> omega

/-- `wrap` is idempotent. -/
theorem wrap_wrap (k : IntKind) (x : Int) : wrap k (wrap k x) = wrap k x :=
  wrap_of_inRange (wrap_inRange k x)

/-- Wrapping an operand first does not change a wrapped sum. -/
theorem wrap_add_wrap_left (k : IntKind) (a b : Int) : wrap k (wrap k a + b) = wrap k (a + b) := by
  unfold wrap
  cases k <;> simp only [IntKind.half, IntKind.modulus] <;> omega

theorem wrap_add_wrap_right (k : IntKind) (a b : Int) :
    wrap k (a + wrap k b) = wrap k (a + b) := by
  rw [Int.add_comm a, wrap_add_wrap_left, Int.add_comm]

/-- `wrap` only depends on its argument modulo `2^bits`. -/
theorem wrap_add_mul_modulus (k : IntKind) (x n : Int) :
    wrap k (x + n * k.modulus) = wrap k x := by
  unfold wrap
  have : x + n * k.modulus + k.half = (x + k.half) + n * k.modulus := by omega
  rw [this, Int.add_mul_emod_self_right]

theorem wrap_mul_wrap_left (k : IntKind) (a b : Int) : wrap k (wrap k a * b) = wrap k (a * b) := by
  have hm : wrap k a = a + (-((a + k.half) / k.modulus)) * k.modulus := by
    unfold wrap
    have := Int.emod_add_ediv_mul (a + k.half) k.modulus
    rw [Int.neg_mul, ← Int.sub_eq_add_neg]
    omega
  rw [hm, Int.add_mul, Int.mul_assoc, Int.mul_comm k.modulus b, ← Int.mul_assoc,
    wrap_add_mul_modulus]

theorem wrap_mul_wrap_right (k : IntKind) (a b : Int) :
    wrap k (a * wrap k b) = wrap k (a * b) := by
  rw [Int.mul_comm a, wrap_mul_wrap_left, Int.mul_comm]

namespace Int'

/-- `+` is commutative. -/
theorem add_comm (k : IntKind) (a b : Int) : add k a b = add k b a := by
  unfold add; rw [Int.add_comm]

/-- `+` is associative despite overflow: `(a + b) + c == a + (b + c)` on `int` and `long`. -/
theorem add_assoc (k : IntKind) (a b c : Int) : add k (add k a b) c = add k a (add k b c) := by
  unfold add
  rw [wrap_add_wrap_left, wrap_add_wrap_right, Int.add_assoc]

/-- `*` is commutative. -/
theorem mul_comm (k : IntKind) (a b : Int) : mul k a b = mul k b a := by
  unfold mul; rw [Int.mul_comm]

/-- `*` is associative despite overflow. -/
theorem mul_assoc (k : IntKind) (a b c : Int) : mul k (mul k a b) c = mul k a (mul k b c) := by
  unfold mul
  rw [wrap_mul_wrap_left, wrap_mul_wrap_right, Int.mul_assoc]

/-- `*` distributes over `+` despite overflow. -/
theorem mul_add (k : IntKind) (a b c : Int) :
    mul k a (add k b c) = add k (mul k a b) (mul k a c) := by
  unfold mul add
  rw [wrap_mul_wrap_right, wrap_add_wrap_left, wrap_add_wrap_right, Int.mul_add]

/-- `a - b == a + (-b)`. -/
theorem sub_eq_add_neg (k : IntKind) (a b : Int) : sub k a b = add k a (neg k b) := by
  unfold sub add neg
  rw [wrap_add_wrap_right, Int.sub_eq_add_neg]

/-- `x - x == 0`. -/
theorem sub_self (k : IntKind) (a : Int) : sub k a a = 0 := by
  unfold sub; rw [Int.sub_self]; exact wrap_of_inRange (by
    unfold InRange; have := half_pos k; omega)

/-- `~a == -a - 1`, so `~~a == a` on values of the kind. -/
theorem bitNot_bitNot {k : IntKind} {a : Int} (h : InRange k a) : bitNot k (bitNot k a) = a := by
  unfold bitNot
  have e : -wrap k (-a - 1) - 1 = wrap k (-a - 1) * (-1) + (-1) := by omega
  rw [e, ← wrap_add_wrap_left, wrap_mul_wrap_left, wrap_add_wrap_left]
  have : (-a - 1) * (-1) + (-1) = a := by omega
  rw [this, wrap_of_inRange h]

/-- `a << 1 == a * 2`: the strength reduction `x * 2 → x << 1` is sound. -/
theorem shl_one (k : IntKind) (a : Int) : shl k a 1 = mul k a 2 := by
  unfold shl mul shiftDistance
  cases k <;> rfl

/-- Floored division and modulo reconstruct the dividend (before wrapping):
`b * (a // b) + a mod b == a` over mathematical integers. -/
theorem fdiv_fmod_reconstruct (a b : Int) : b * Int.fdiv a b + Int.fmod a b = a := by
  exact Int.mul_fdiv_add_fmod a b

/-- `a mod b` takes the sign of a positive divisor: `0 ≤ a mod b < b`. -/
theorem floorMod_pos_range {k : IntKind} {a b r : Int} (hb : 0 < b) (h : floorMod k a b = some r)
    (hbk : InRange k b) : 0 ≤ r ∧ r < b := by
  unfold floorMod at h
  have hb0 : b ≠ 0 := by omega
  simp only [hb0, ite_false, Option.some.injEq] at h
  subst h
  have h1 : 0 ≤ Int.fmod a b := Int.fmod_nonneg_of_pos a hb
  have h2 : Int.fmod a b < b := Int.fmod_lt_of_pos a hb
  have hr : InRange k (Int.fmod a b) := by unfold InRange at *; omega
  rw [wrap_of_inRange hr]
  exact ⟨h1, h2⟩

/-- Division by zero is the only failure of `//` and `mod`. -/
theorem floorDiv_isSome_iff (k : IntKind) (a b : Int) : (floorDiv k a b).isSome ↔ b ≠ 0 := by
  unfold floorDiv; by_cases h : b = 0 <;> simp [h]

theorem floorMod_isSome_iff (k : IntKind) (a b : Int) : (floorMod k a b).isSome ↔ b ≠ 0 := by
  unfold floorMod; by_cases h : b = 0 <;> simp [h]

/-- The single overflow of floored division: `MIN_VALUE // -1 == MIN_VALUE`. -/
theorem floorDiv_min_neg_one (k : IntKind) : floorDiv k (-k.half) (-1) = some (-k.half) := by
  cases k <;> decide

end Int'

end BabbleFormal.Core
